package br.com.nexuslauncher.game.runtime;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Fail-closed metadata selection for the split Pojav runtime assets.
 * This class deliberately does not download, decompress, authenticate, or install artifacts.
 * A caller must bind the supplied asset list to one release and authenticate its metadata/digests.
 */
public final class RuntimePackageMetadataSelector {
    private static final Pattern SHA256 = Pattern.compile("(?i)[0-9a-f]{64}");

    private RuntimePackageMetadataSelector() { }

    /**
     * Select exactly one universal payload and exactly one ARM64 payload from one release's asset
     * metadata. The selection is diagnostic only: the current installer cannot install TAR.XZ.
     */
    public static Selection selectPojavArm64(List<AssetMetadata> assets, int javaMajor) throws IOException {
        if (assets == null) throw new IOException("Metadados de assets ausentes.");
        if (javaMajor != 8 && javaMajor != 17 && javaMajor != 21 && javaMajor != 25) {
            throw new IOException("Java deve ser 8, 17, 21 ou 25.");
        }

        List<AssetMetadata> universal = new ArrayList<AssetMetadata>();
        List<AssetMetadata> arm64 = new ArrayList<AssetMetadata>();
        for (AssetMetadata asset : assets) {
            if (asset == null || asset.name == null) throw new IOException("Metadados de asset inválidos.");
            validateAssetName(asset.name);
            String name = asset.name.toLowerCase(Locale.ROOT);
            if ("universal.tar.xz".equals(name)) {
                validateSelectedAsset(asset);
                universal.add(asset);
            } else if ("bin-arm64.tar.xz".equals(name) || "bin-aarch64.tar.xz".equals(name)) {
                validateSelectedAsset(asset);
                arm64.add(asset);
            }
        }
        if (universal.size() != 1) {
            throw new IOException(universal.isEmpty()
                    ? "Asset universal.tar.xz ausente; pacote Pojav incompleto."
                    : "Metadados ambíguos: mais de um asset universal.tar.xz.");
        }
        if (arm64.size() != 1) {
            throw new IOException(arm64.isEmpty()
                    ? "Asset bin-arm64.tar.xz/bin-aarch64.tar.xz ausente; pacote Pojav incompleto."
                    : "Metadados ambíguos: múltiplos assets ARM64 no mesmo pacote.");
        }
        return new Selection(javaMajor, universal.get(0), arm64.get(0));
    }

    private static void validateAssetName(String name) throws IOException {
        if (name.length() == 0 || name.length() > 128 || name.indexOf('/') >= 0
                || name.indexOf('\\') >= 0 || name.indexOf('\u0000') >= 0
                || ".".equals(name) || "..".equals(name)) {
            throw new IOException("Nome de asset inválido.");
        }
    }

    private static void validateSelectedAsset(AssetMetadata asset) throws IOException {
        validateAssetName(asset.name);
        if (!SHA256.matcher(asset.sha256 == null ? "" : asset.sha256).matches()) {
            throw new IOException("SHA-256 ausente ou inválido em " + asset.name + ".");
        }
        if (asset.downloadUrl == null || asset.downloadUrl.length() == 0
                || asset.downloadUrl.length() > 4096) {
            throw new IOException("URL do asset ausente ou excede o limite.");
        }
        final URI uri;
        try {
            uri = new URI(asset.downloadUrl);
        } catch (URISyntaxException e) {
            throw new IOException("URL do asset inválida.", e);
        }
        String scheme = uri.getScheme();
        int port = uri.getPort();
        if (!uri.isAbsolute() || uri.isOpaque() || scheme == null
                || !"https".equalsIgnoreCase(scheme) || uri.getHost() == null
                || uri.getHost().length() == 0 || uri.getRawAuthority() == null
                || uri.getUserInfo() != null || uri.getRawPath() == null
                || uri.getFragment() != null
                || port == 0 || port > 65535) {
            throw new IOException("Asset deve usar URL HTTPS absoluta, válida e sem credenciais ou fragmento.");
        }
    }

    public static final class AssetMetadata {
        public final String name;
        public final String downloadUrl;
        /** Syntax-checked only. A syntactically valid digest is not proof of publisher identity. */
        public final String sha256;
        public AssetMetadata(String name, String downloadUrl, String sha256) {
            this.name = name;
            this.downloadUrl = downloadUrl;
            this.sha256 = sha256;
        }
    }

    public static final class Selection {
        public final int javaMajor;
        public final AssetMetadata universal;
        public final AssetMetadata arm64;
        /** Always false until a secure paired TAR.XZ installer exists. */
        public final boolean installable = false;
        public final String diagnostic = "Seleção concluída, mas não instalável: ambos os TAR.XZ precisam de "
                + "extração validada e digestos autenticados independentemente.";
        private Selection(int javaMajor, AssetMetadata universal, AssetMetadata arm64) {
            this.javaMajor = javaMajor;
            this.universal = universal;
            this.arm64 = arm64;
        }
        public List<AssetMetadata> orderedAssets() {
            List<AssetMetadata> result = new ArrayList<AssetMetadata>(2);
            result.add(universal);
            result.add(arm64);
            return Collections.unmodifiableList(result);
        }
    }
}
