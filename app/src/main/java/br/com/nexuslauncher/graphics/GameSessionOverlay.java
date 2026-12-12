package br.com.nexuslauncher.graphics;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Small in-game session drawer. It is intentionally not a virtual-control layout:
 * the game surface remains responsible for ordinary touch input.
 */
public final class GameSessionOverlay extends FrameLayout {
    public interface Listener {
        void onForceClose();
        void onResolutionChanged(int percent);
        void onSendKey(int androidKeyCode, int unicodeChar, int metaState);
    }

    private static final int PANEL_BG = Color.rgb(19, 23, 30);
    private static final int CARD_BG = Color.rgb(29, 35, 44);
    private static final int ACCENT = Color.rgb(137, 213, 246);
    private static final int TEXT = Color.rgb(242, 246, 250);
    private static final int MUTED = Color.rgb(157, 166, 178);
    private static final int DANGER = Color.rgb(166, 57, 63);
    private static final int MAX_LOG_CHARS = 30000;

    private final Listener listener;
    private final int panelWidth;
    private final View scrim;
    private final LinearLayout drawer;
    private final TextView gear;
    private TextView forceCloseButton;
    private TextView resolutionLabel;
    private TextView logText;
    private ScrollView logScroll;
    private SeekBar resolutionSeek;
    private Spinner keySpinner;
    private final StringBuilder logBuffer = new StringBuilder();
    private boolean drawerOpen;
    private boolean logRenderScheduled;
    private int animationGeneration;
    private int resolutionPercent = 100;

    public GameSessionOverlay(Context context, View gameSurface, Listener listener) {
        super(context);
        if (gameSurface == null || listener == null) {
            throw new IllegalArgumentException("A superfície do jogo e o listener são obrigatórios.");
        }
        this.listener = listener;
        int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        panelWidth = Math.min(dp(360), Math.max(dp(260), screenWidth - dp(58)));

        addView(gameSurface, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        scrim = new View(context);
        scrim.setBackgroundColor(0x99000000);
        scrim.setAlpha(0f);
        scrim.setVisibility(GONE);
        scrim.setOnClickListener(v -> closeDrawer());
        addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        drawer = buildDrawer(context);
        LayoutParams drawerParams = new LayoutParams(panelWidth, LayoutParams.MATCH_PARENT, Gravity.START);
        drawer.setTranslationX(-panelWidth);
        drawer.setVisibility(GONE);
        addView(drawer, drawerParams);

        gear = new TextView(context);
        gear.setText("⚙");
        gear.setTextColor(TEXT);
        gear.setTextSize(25);
        gear.setGravity(Gravity.CENTER);
        gear.setBackground(round(0xE6222933, 100));
        gear.setElevation(dp(12));
        gear.setContentDescription("Configurações rápidas do jogo");
        gear.setClickable(true);
        gear.setFocusable(true);
        gear.setOnClickListener(v -> {
            if (drawerOpen) closeDrawer();
            else openDrawer();
        });
        LayoutParams gearParams = new LayoutParams(dp(52), dp(44), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        gearParams.topMargin = dp(10);
        addView(gear, gearParams);
    }

    private LinearLayout buildDrawer(Context context) {
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14), dp(12), dp(14), dp(12));
        panel.setBackground(round(PANEL_BG, 0));
        panel.setElevation(dp(18));

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label("SESSÃO DO JOGO", 15, TEXT, true);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(44), 1f));
        TextView close = label("×", 29, MUTED, false);
        close.setGravity(Gravity.CENTER);
        close.setOnClickListener(v -> closeDrawer());
        header.addView(close, new LinearLayout.LayoutParams(dp(42), dp(44)));
        panel.addView(header);

        ScrollView contentScroll = new ScrollView(context);
        contentScroll.setFillViewport(false);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);

        forceCloseButton = button("Forçar encerramento", DANGER);
        forceCloseButton.setOnClickListener(v -> {
            forceCloseButton.setText("Encerrando jogo…");
            forceCloseButton.setEnabled(false);
            listener.onForceClose();
        });
        content.addView(forceCloseButton, params(-1, dp(46), 0, 0, 0, 12));

        content.addView(label("RESOLUÇÃO", 12, MUTED, true), params(-1, dp(28), 0, 0, 0, 0));
        resolutionLabel = label("100%", 17, ACCENT, true);
        content.addView(resolutionLabel, params(-1, dp(25), 0, 0, 0, 2));
        resolutionSeek = new SeekBar(context);
        resolutionSeek.setMax(99);
        resolutionSeek.setProgress(99);
        resolutionSeek.setContentDescription("Escala de resolução de 1 a 100 por cento");
        content.addView(resolutionSeek, params(-1, dp(38), 0, 0, 0, 2));
        TextView resolutionHint = label("Menor escala reduz a resolução do buffer gráfico.", 10, MUTED, false);
        content.addView(resolutionHint, params(-1, dp(34), 0, 0, 0, 10));
        resolutionSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private int pendingPercent = 100;
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                pendingPercent = progress + 1;
                resolutionLabel.setText(pendingPercent + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                resolutionPercent = pendingPercent;
                listener.onResolutionChanged(resolutionPercent);
            }
        });

        content.addView(label("ENVIAR TECLA", 12, MUTED, true), params(-1, dp(28), 0, 0, 0, 0));
        keySpinner = new Spinner(context);
        ArrayAdapter<KeyOption> adapter = new ArrayAdapter<KeyOption>(context,
                android.R.layout.simple_spinner_item, keyOptions());
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        keySpinner.setAdapter(adapter);
        content.addView(keySpinner, params(-1, dp(48), 0, 0, 0, 5));

        TextView sendKey = button("Enviar tecla", CARD_BG);
        sendKey.setOnClickListener(v -> sendSelectedKey());
        content.addView(sendKey, params(-1, dp(42), 0, 0, 0, 14));

        LinearLayout logHeader = new LinearLayout(context);
        logHeader.setGravity(Gravity.CENTER_VERTICAL);
        logHeader.addView(label("LOGS DA SESSÃO", 12, MUTED, true),
                new LinearLayout.LayoutParams(0, dp(30), 1f));
        logHeader.addView(label("AO VIVO", 9, ACCENT, true),
                new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)));
        content.addView(logHeader);

        logScroll = new ScrollView(context);
        logScroll.setFillViewport(true);
        logScroll.setBackground(round(0xFF090C11, 8));
        logText = label("Aguardando saída do Minecraft…", 10, 0xFFD7E0EA, false);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setGravity(Gravity.TOP | Gravity.START);
        logText.setPadding(dp(9), dp(8), dp(9), dp(8));
        logScroll.addView(logText, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        content.addView(logScroll, params(-1, dp(190), 0, 0, 0, 8));

        TextView note = label("Os logs mostram a saída atual da JVM. O painel pode ser fechado sem interromper o jogo.",
                10, MUTED, false);
        content.addView(note, params(-1, LayoutParams.WRAP_CONTENT, 0, 0, 0, 12));

        contentScroll.addView(content, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        panel.addView(contentScroll, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, 0, 1f));
        return panel;
    }

    private void sendSelectedKey() {
        Object selected = keySpinner.getSelectedItem();
        if (!(selected instanceof KeyOption)) return;
        KeyOption option = (KeyOption) selected;
        int unicode = 0;
        try {
            KeyCharacterMap map = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
            unicode = map.get(option.keyCode, 0);
        } catch (RuntimeException ignored) {
            // Non-printable and platform-specific keys are still sent with Unicode zero.
        }
        if (unicode < 0 || unicode > Character.MAX_VALUE) unicode = 0;
        listener.onSendKey(option.keyCode, unicode, 0);
    }

    public void openDrawer() {
        if (drawerOpen) return;
        drawerOpen = true;
        final int generation = ++animationGeneration;
        scrim.setVisibility(VISIBLE);
        drawer.setVisibility(VISIBLE);
        scrim.animate().alpha(1f).setDuration(180L)
                .withEndAction(() -> { if (generation == animationGeneration) scrim.setAlpha(1f); })
                .start();
        drawer.animate().translationX(0f).setDuration(220L)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> { if (generation == animationGeneration) drawer.setTranslationX(0f); })
                .start();
    }

    public void closeDrawer() {
        if (!drawerOpen) return;
        drawerOpen = false;
        final int generation = ++animationGeneration;
        scrim.animate().alpha(0f).setDuration(160L)
                .withEndAction(() -> {
                    if (generation == animationGeneration && !drawerOpen) scrim.setVisibility(GONE);
                }).start();
        drawer.animate().translationX(-panelWidth).setDuration(180L)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (generation == animationGeneration && !drawerOpen) drawer.setVisibility(GONE);
                }).start();
    }

    public void appendLog(String line) {
        if (line == null || line.length() == 0) return;
        Runnable append = () -> {
            logBuffer.append(line).append('\n');
            if (logBuffer.length() > MAX_LOG_CHARS) {
                int removeTo = logBuffer.length() - MAX_LOG_CHARS;
                int newline = logBuffer.indexOf("\n", removeTo);
                logBuffer.delete(0, newline >= 0 ? newline + 1 : removeTo);
            }
            if (!logRenderScheduled) {
                logRenderScheduled = true;
                postDelayed(() -> {
                    logRenderScheduled = false;
                    logText.setText(logBuffer.toString());
                    logScroll.fullScroll(View.FOCUS_DOWN);
                }, 100L);
            }
        };
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) append.run();
        else post(append);
    }

    /** Re-enables force-close when a tap happened before the isolated process existed. */
    public void setForceCloseAvailable(boolean available) {
        forceCloseButton.setEnabled(available);
        forceCloseButton.setText(available ? "Forçar encerramento" : "Encerrando jogo…");
    }

    public void setResolutionPercent(int percent) {
        int value = Math.max(1, Math.min(100, percent));
        resolutionPercent = value;
        resolutionSeek.setProgress(value - 1);
        resolutionLabel.setText(value + "%");
    }

    public int getResolutionPercent() { return resolutionPercent; }

    private static List<KeyOption> keyOptions() {
        List<KeyOption> options = new ArrayList<KeyOption>();
        Set<Integer> seen = new HashSet<Integer>();
        Field[] fields = KeyEvent.class.getFields();
        for (Field field : fields) {
            if (!field.getName().startsWith("KEYCODE_")
                    || field.getType() != int.class
                    || !Modifier.isStatic(field.getModifiers())
                    || !Modifier.isFinal(field.getModifiers())) continue;
            try {
                int code = field.getInt(null);
                if (code == KeyEvent.KEYCODE_UNKNOWN || !seen.add(code)) continue;
                options.add(new KeyOption(code, field.getName().substring("KEYCODE_".length())));
            } catch (IllegalAccessException ignored) { }
        }
        Collections.sort(options, new Comparator<KeyOption>() {
            @Override public int compare(KeyOption left, KeyOption right) {
                return left.label.compareTo(right.label);
            }
        });
        return options;
    }

    private static final class KeyOption {
        final int keyCode;
        final String label;
        KeyOption(int keyCode, String label) {
            this.keyCode = keyCode;
            this.label = label;
        }
        @Override public String toString() { return label.replace('_', ' '); }
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView text = new TextView(getContext());
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        text.setGravity(Gravity.CENTER_VERTICAL);
        return text;
    }

    private TextView button(String value, int background) {
        TextView view = label(value, 13, TEXT, true);
        view.setGravity(Gravity.CENTER);
        view.setBackground(round(background, 10));
        view.setClickable(true);
        view.setFocusable(true);
        return view;
    }

    private static LinearLayout.LayoutParams params(int width, int height,
            int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, height);
        p.setMargins(left, top, right, bottom);
        return p;
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}