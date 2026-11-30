package br.com.nexuslauncher.accounts.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.LruCache;
import android.widget.ImageView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Lifecycle-owned asynchronous skin-head loader for account rows. Call load/clear on the UI thread,
 * and close it when its owning screen is destroyed. Offline profiles get a neutral silhouette and
 * are never looked up by name or UUID (their local UUID does not imply a premium identity).
 */
public final class SkinHeadLoader implements AutoCloseable {
    private static final int CONNECT_TIMEOUT_MS = 7000;
    private static final int READ_TIMEOUT_MS = 9000;
    private static final int MAX_PROFILE_BYTES = 256 * 1024;
    private static final int MAX_SKIN_BYTES = 1024 * 1024;
    private static final int MAX_SKIN_DIMENSION = 1024;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService workers = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "nexus-skin-head");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<ImageView, Request> requests = new WeakHashMap<>();
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };
    private volatile boolean closed;

    /**
     * Displays the player's head for an explicitly authenticated Microsoft/Ely.by profile.
     * Passing OFFLINE always displays the fallback and performs no network request.
     */
    public void load(ImageView target, SkinLookupPolicy.Source source, String profileUuid, String profileName) {
        if (target == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> load(target, source, profileUuid, profileName));
            return;
        }
        if (closed) {
            target.setImageDrawable(new PlaceholderDrawable());
            return;
        }
        cancelRequest(target);
        target.setImageDrawable(new PlaceholderDrawable());
        String canonicalUuid = SkinLookupPolicy.normalizeOnlineUuid(source, profileUuid);
        if (canonicalUuid == null) return;
        String lookup = source == SkinLookupPolicy.Source.ELY_BY
                ? SkinLookupPolicy.elySkinUrl(source, canonicalUuid, profileName)
                : SkinLookupPolicy.profileUrl(source, canonicalUuid);
        if (lookup == null) return;

        Bitmap cached = cache.get(lookup);
        if (cached != null) {
            target.setImageBitmap(cached);
            return;
        }
        Request request = new Request(target);
        synchronized (requests) { requests.put(target, request); }
        request.future = workers.submit(() -> {
            Bitmap result = null;
            try {
                result = loadHead(source, canonicalUuid, lookup);
                if (result != null && !closed && !Thread.currentThread().isInterrupted()) cache.put(lookup, result);
            } catch (Exception ignored) {
                // Missing/unsupported skin, offline use, or transient network failure: keep silhouette.
            }
            Bitmap finished = result;
            main.post(() -> applyIfCurrent(request, finished));
        });
    }

    /** Cancels a row request and restores the neutral placeholder. */
    public void clear(ImageView target) {
        if (target == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> clear(target));
            return;
        }
        cancelRequest(target);
        target.setImageDrawable(new PlaceholderDrawable());
    }

    private void applyIfCurrent(Request request, Bitmap bitmap) {
        if (closed) return;
        ImageView target = request.target.get();
        if (target == null) return;
        synchronized (requests) {
            if (requests.get(target) != request) return;
            requests.remove(target);
        }
        if (bitmap != null) target.setImageBitmap(bitmap);
        // On failure the placeholder already set by load() remains visible.
    }

    private void cancelRequest(ImageView target) {
        Request previous;
        synchronized (requests) { previous = requests.remove(target); }
        if (previous != null && previous.future != null) previous.future.cancel(true);
    }

    private Bitmap loadHead(SkinLookupPolicy.Source source, String uuid, String lookup) throws Exception {
        // Normalize again at the worker boundary; never let a caller turn a name/offline UUID
        // into a lookup, even if this method is refactored or called from another entry point.
        String canonicalUuid = SkinLookupPolicy.normalizeOnlineUuid(source, uuid);
        if (canonicalUuid == null) return null;
        String textureUrl;
        if (source == SkinLookupPolicy.Source.MICROSOFT) {
            String profileUrl = SkinLookupPolicy.profileUrl(source, canonicalUuid);
            if (profileUrl == null) return null;
            byte[] profileBytes = fetch(profileUrl, MAX_PROFILE_BYTES, "sessionserver.mojang.com");
            JSONObject profile = new JSONObject(new String(profileBytes, java.nio.charset.StandardCharsets.UTF_8));
            String returnedId = profile.optString("id", "");
            if (!canonicalUuid.replace("-", "").equalsIgnoreCase(returnedId))
                throw new IOException("Skin profile did not match the authenticated UUID");
            org.json.JSONArray properties = profile.optJSONArray("properties");
            String encoded = null;
            if (properties != null) {
                for (int i = 0; i < properties.length(); i++) {
                    JSONObject property = properties.optJSONObject(i);
                    if (property != null && "textures".equals(property.optString("name"))) {
                        encoded = property.optString("value", null);
                        break;
                    }
                }
            }
            if (encoded == null || encoded.length() > 128 * 1024)
                throw new IOException("Skin metadata missing or too large");
            byte[] decoded;
            try { decoded = Base64.decode(encoded, Base64.NO_WRAP); }
            catch (IllegalArgumentException invalidBase64) { throw new IOException("Invalid skin metadata", invalidBase64); }
            JSONObject textures = new JSONObject(new String(decoded, java.nio.charset.StandardCharsets.UTF_8))
                    .getJSONObject("textures").getJSONObject("SKIN");
            textureUrl = SkinLookupPolicy.secureMojangTextureUrl(textures.getString("url"));
            if (textureUrl == null) throw new IOException("Untrusted skin texture URL");
        } else if (source == SkinLookupPolicy.Source.ELY_BY) {
            textureUrl = lookup;
            if (textureUrl == null) return null;
        } else {
            return null;
        }
        byte[] png = fetch(textureUrl, MAX_SKIN_BYTES,
                source == SkinLookupPolicy.Source.ELY_BY ? "skinsystem.ely.by" : "textures.minecraft.net");
        return decodeHead(png);
    }

    private static byte[] fetch(String address, int maxBytes, String allowedHost) throws IOException {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(address);
            if (!"https".equalsIgnoreCase(url.getProtocol()) || !allowedHost.equalsIgnoreCase(url.getHost())
                    || url.getUserInfo() != null || (url.getPort() != -1 && url.getPort() != 443))
                throw new IOException("Refusing untrusted skin URL");
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json,image/png");
            connection.setRequestProperty("User-Agent", "NexusLauncher/0.1.0");
            int status = connection.getResponseCode();
            if ("skinsystem.ely.by".equals(allowedHost) && (status == 301 || status == 302 || status == 307 || status == 308)) {
                String secureRedirect = SkinLookupPolicy.secureElyRedirect(connection.getHeaderField("Location"));
                if (secureRedirect == null) throw new IOException("Untrusted Ely.by redirect");
                return fetch(secureRedirect, maxBytes, "ely.by");
            }
            if (status != HttpURLConnection.HTTP_OK) throw new IOException("Skin service HTTP " + status);
            int declaredLength = connection.getContentLength();
            if (declaredLength > maxBytes) throw new IOException("Skin response too large");
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("Skin request cancelled");
                    total += count;
                    if (total > maxBytes) throw new IOException("Skin response too large");
                    output.write(buffer, 0, count);
                }
                return output.toByteArray();
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static boolean isTextureUrl(String address) {
        try {
            URL url = new URL(address);
            return "https".equalsIgnoreCase(url.getProtocol())
                    && "textures.minecraft.net".equalsIgnoreCase(url.getHost())
                    && url.getUserInfo() == null && url.getPort() == -1
                    && url.getQuery() == null && url.getRef() == null
                    && url.getPath().matches("/texture/[0-9a-fA-F]{32,128}");
        } catch (Exception ignored) {
            return false;
        }
    }

    private static Bitmap decodeHead(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 24 || !hasPngSignature(bytes))
            throw new IOException("Skin response is not a PNG image");
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        boolean legacy = bounds.outWidth == 64 && bounds.outHeight == 32;
        boolean modern = bounds.outWidth == 64 && bounds.outHeight == 64;
        if ((!legacy && !modern) || bounds.outWidth > MAX_SKIN_DIMENSION
                || bounds.outHeight > MAX_SKIN_DIMENSION)
            throw new IOException("Unsupported skin dimensions");

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        options.inScaled = false;
        Bitmap skin = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (skin == null || skin.getWidth() != 64 || (skin.getHeight() != 32 && skin.getHeight() != 64)) {
            if (skin != null) skin.recycle();
            throw new IOException("Invalid skin image");
        }
        Bitmap head = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        boolean success = false;
        try {
            Canvas canvas = new Canvas(head);
            Paint paint = new Paint();
            paint.setFilterBitmap(false);
            canvas.drawBitmap(skin, new Rect(8, 8, 16, 16), new Rect(0, 0, 16, 16), paint);
            // Head overlay occupies the same coordinates in both 64x32 and 64x64 layouts.
            canvas.drawBitmap(skin, new Rect(40, 8, 48, 16), new Rect(0, 0, 16, 16), paint);
            success = true;
            return head;
        } finally {
            skin.recycle();
            if (!success) head.recycle();
        }
    }

    private static boolean hasPngSignature(byte[] bytes) {
        return (bytes[0] & 0xff) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4e
                && bytes[3] == 0x47 && bytes[4] == 0x0d && bytes[5] == 0x0a
                && bytes[6] == 0x1a && bytes[7] == 0x0a;
    }

    @Override public void close() {
        closed = true;
        synchronized (requests) {
            for (Request request : requests.values())
                if (request.future != null) request.future.cancel(true);
            requests.clear();
        }
        workers.shutdownNow();
        cache.evictAll();
    }

    private static final class Request {
        final WeakReference<ImageView> target;
        volatile Future<?> future;
        Request(ImageView target) { this.target = new WeakReference<>(target); }
    }

    /** Deliberately generic; does not imitate Steve/Alex for local/offline accounts. */
    private static final class PlaceholderDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            float side = Math.min(b.width(), b.height());
            float left = b.left + (b.width() - side) / 2f;
            float top = b.top + (b.height() - side) / 2f;
            float scale = side / 32f;
            paint.setColor(Color.rgb(48, 54, 64));
            canvas.drawRoundRect(new RectF(left, top, left + side, top + side), 5 * scale, 5 * scale, paint);
            paint.setColor(Color.rgb(157, 166, 178));
            canvas.drawCircle(left + 16 * scale, top + 11 * scale, 5 * scale, paint);
            canvas.drawRoundRect(new RectF(left + 7 * scale, top + 19 * scale,
                    left + 25 * scale, top + 29 * scale), 7 * scale, 7 * scale, paint);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }
}
