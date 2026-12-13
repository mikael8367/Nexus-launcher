package br.com.nexuslauncher.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.text.InputType;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import br.com.nexuslauncher.accounts.OfflineAccountStore;
import br.com.nexuslauncher.accounts.CustomAuthServers;
import br.com.nexuslauncher.accounts.ui.AccountSignInUi;
import br.com.nexuslauncher.data.CatalogClient;
import br.com.nexuslauncher.data.CurseForgeApiClient;
import br.com.nexuslauncher.data.CurseForgeApiKeyStore;
import br.com.nexuslauncher.data.LoaderEntry;
import br.com.nexuslauncher.data.VersionEntry;
import br.com.nexuslauncher.data.VersionCatalogFilter;
import br.com.nexuslauncher.game.install.VanillaInstaller;
import br.com.nexuslauncher.game.install.ModLoaderPreparer;
import br.com.nexuslauncher.game.install.ModLoaderInstallerDownloader;
import br.com.nexuslauncher.game.runtime.RuntimeManager;
import br.com.nexuslauncher.game.runtime.RuntimeRegistry;
import br.com.nexuslauncher.game.launch.LaunchFlowController;
import br.com.nexuslauncher.game.launch.JavaVersionOutput;
import br.com.nexuslauncher.runtime.AndroidJliLaunchService;
import br.com.nexuslauncher.runtime.JliJavaVersionCheck;
import br.com.nexuslauncher.runtime.JliRuntimeTerminator;
import br.com.nexuslauncher.graphics.GameWindowSurface;
import br.com.nexuslauncher.graphics.GlfwGameSurfaceView;
import br.com.nexuslauncher.graphics.GameSessionOverlay;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicLong;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Interface inicial do Nexus Launcher; ainda não executa nem instala o jogo. */
public final class LauncherActivity extends Activity {
    private static final String PREFS = "nexus_launcher_preferences";
    // Keep this list aligned with the loaders actually exposed by CatalogClient.
    private static final String[] LOADER_IDS = {"fabric", "quilt", "forge", "neoforge", "optifine"};
    private static final String[] LOADER_LABELS = {"Fabric", "Quilt", "Forge", "NeoForge", "OptiFine"};
    private static final VersionCatalogFilter.Category[] VERSION_FILTER_CATEGORIES = {
            VersionCatalogFilter.Category.ALL, VersionCatalogFilter.Category.RELEASE,
            VersionCatalogFilter.Category.SNAPSHOT, VersionCatalogFilter.Category.BETA,
            VersionCatalogFilter.Category.ALPHA, VersionCatalogFilter.Category.OTHER
    };
    private static final String[] VERSION_FILTER_LABELS = {
            "Todas", "Release", "Snapshot", "Beta", "Alpha", "Outras"
    };
    private static final int BG = Color.rgb(12, 14, 19);
    private static final int CARD = Color.rgb(24, 27, 34);
    private static final int MUTED = Color.rgb(157, 166, 178);
    private static final int WHITE = Color.rgb(242, 246, 250);
    private static final int ACCENT = Color.rgb(137, 213, 246);
    private static final int INK = Color.rgb(13, 27, 38);
    private static final Object INSTALL_LOCK = new Object();
    private static Object activeVanillaInstallToken;
    private static VanillaInstaller.InstallTask activeVanillaInstallTask;
    // Loader work is process-scoped, so a screen recreation does not cancel a synchronous download.
    private static Object activeLoaderDownloadToken;
    private static volatile boolean loaderDownloadInProgress;
    private static volatile String loaderDownloadMessage = "Nenhum download de loader iniciado.";
    private static final ExecutorService LOADER_DOWNLOAD_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "nexus-loader-download");
        t.setDaemon(true);
        return t;
    });
    private static final Executor MAIN_EXECUTOR = new Executor() {
        private final Handler handler = new Handler(Looper.getMainLooper());
        @Override public void execute(Runnable command) { handler.post(command); }
    };

    private final Handler main = new Handler(Looper.getMainLooper());
    private Object observedInstallToken;
    private Object observedLoaderDownloadToken;
    private final Runnable loaderDownloadPoll = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            synchronized (INSTALL_LOCK) {
                if (activeLoaderDownloadToken != null) observedLoaderDownloadToken = activeLoaderDownloadToken;
                else observedLoaderDownloadToken = null;
            }
            updateLoaderControls();
            if (loaderDownloadInProgress) main.postDelayed(this, 500L);
        }
    };
    private final Runnable globalInstallPoll = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed() || observedInstallToken == null) return;
            boolean stillActive;
            synchronized (INSTALL_LOCK) {
                stillActive = activeVanillaInstallToken == observedInstallToken;
                if (stillActive) installTask = activeVanillaInstallTask;
            }
            if (stillActive) {
                main.postDelayed(this, 500L);
            } else {
                observedInstallToken = null;
                installTask = null;
                installInProgress = false;
                installMessage = "A preparação anterior terminou durante a troca de tela. Se foi interrompida, tente novamente.";
                updateInstallControls();
            }
        }
    };
    private ExecutorService worker;
    private LinearLayout root, content, nav;
    private TextView statusText, pageTitle, installStatusView;
    private NexusActionButton prepareVersionButton, cancelInstallButton;
    private VanillaInstaller.InstallTask installTask;
    private RuntimeManager runtimeManager;
    private RuntimeManager.Operation runtimeScanOperation;
    private final List<RuntimeRegistry.Entry> runtimeEntries = new ArrayList<>();
    private NexusActionButton runtimeScanButton;
    private TextView runtimeDiagnosticView;
    private GameWindowSurface graphicsSurface;
    private GlfwGameSurfaceView gameSurfaceView;
    private GameSessionOverlay gameSessionOverlay;
    private AndroidJliLaunchService.InputSender gameInputSender;
    private LaunchFlowController.Handle gameLaunchHandle;
    private boolean launchFlowStarted;
    private boolean restoringGameSurface;
    private NexusActionButton graphicsToggleButton;
    private TextView graphicsDiagnosticView;
    private NexusActionButton downloadLoaderButton;
    private TextView loaderDownloadStatusView;
    private String runtimeScanMessage = "Toque em Atualizar diagnóstico para procurar runtimes locais.";
    private boolean runtimeScanInProgress;
    private boolean runtimeScanComplete;
    private int runtimeScanGeneration;
    private String installMessage = "Nenhuma preparação iniciada.";
    private boolean installInProgress = false;
    private int installGeneration = 0;
    private final TextView[] navItems = new TextView[6];
    private OfflineAccountStore offlineAccounts;
    private boolean launchInProgress;
    private AlertDialog launchDialog;
    private ExecutorService launchWorker;
    private NexusActionButton runtimeInstallButton;
    private NexusActionButton runtimeOfficialInstallButton;
    private NexusActionButton runtimeVersionButton;
    private boolean runtimeInstallInProgress;
    private int runtimeInstallGeneration;
    private String runtimeInstallMessage = "";
    private RuntimeManager.Operation runtimeInstallOperation;
    private boolean runtimeVersionCheckInProgress;
    private int runtimeVersionGeneration;
    private AccountSignInUi accountSignInUi;
    private List<VersionEntry> versions = new ArrayList<>();
    private List<LoaderEntry> loaderVersions = new ArrayList<>();
    private String selectedGameVersion = "";
    private VersionCatalogFilter.Category versionFilterCategory = VersionCatalogFilter.Category.ALL;
    private String versionSearchQuery = "";
    private Runnable versionPickerRefresh;
    private String selectedLoader = "fabric";
    private String selectedLoaderVersion = "";
    private String catalogMessage = "Catálogo aguardando carregamento";
    private String loaderCatalogMessage = "Selecione uma versão do Minecraft primeiro.";
    private int page = 0;
    private boolean animations = true;
    private boolean keepAwake = false;
    private String selectedRuntimeId = "auto";
    private String selectedRendererId = "auto";
    private boolean loadingVersions = false;
    private boolean loadingLoaderVersions = false;
    private boolean loaderVersionPickerPending = false;
    private int renderGeneration = 0;
    private EditText modSearchInput;
    private TextView modSearchStatusView;
    private TextView modSearchResultsHeader;
    private LinearLayout modSearchResultsView;
    private String modSearchQuery = "";
    private boolean modrinthUseSelectedFilters;
    private String modSearchMessage = "Busque mods públicos no Modrinth ou no CurseForge pela API oficial.";
    private List<br.com.nexuslauncher.data.ModSearchClient.ModProject> modSearchResults = new ArrayList<>();
    private List<CurseForgeApiClient.ModProject> curseForgeResults = new ArrayList<>();
    private boolean displayingCurseForge;
    private boolean modSearchInProgress;
    private int modSearchGeneration;
    private CurseForgeApiKeyStore curseForgeKeyStore;
    private String curseForgeSessionKey;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        curseForgeKeyStore = new CurseForgeApiKeyStore(this);
        worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "nexus-catalog");
            t.setDaemon(true);
            return t;
        });
        offlineAccounts = new OfflineAccountStore(this);
        accountSignInUi = new AccountSignInUi(this);
        readPreferences();
        adoptActiveVanillaInstall();
        if (state != null) page = Math.max(0, Math.min(5, state.getInt("page", 0)));
        buildShell();
        showPage(page, false);
        refreshCatalog();
        // Restore Keystore-authenticated runtime receipts into this session's registry.
        // Without this, a cold start left the registry empty and JOGAR always failed
        // until the user manually re-scanned in Settings.
        refreshRuntimeDiagnostics();
        accountSignInUi.handleMicrosoftCallback(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (accountSignInUi != null) accountSignInUi.handleMicrosoftCallback(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        if (accountSignInUi != null) accountSignInUi.onHostResumed();
    }

    @Override protected void onPause() {
        stopGraphicsDiagnostic();
        super.onPause();
    }

    private void readPreferences() {
        android.content.SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        // Be defensive about malformed or legacy preference values; null here would
        // otherwise crash rendering and loader-catalog lookups on startup.
        selectedGameVersion = safeText(p.getString("game_version", ""));
        selectedLoader = normalizeLoader(p.getString("loader", "fabric"));
        selectedLoaderVersion = safeText(p.getString("loader_version", ""));
        animations = p.getBoolean("animations", true);
        keepAwake = p.getBoolean("keep_awake", false);
        selectedRuntimeId = normalizeRuntimePreference(p.getString("runtime_id", "auto"));
        selectedRendererId = normalizeRendererPreference(p.getString("renderer_id", "auto"));
        applyKeepAwake();
    }

    private void savePreferences() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("game_version", selectedGameVersion)
                .putString("loader", selectedLoader)
                .putString("loader_version", selectedLoaderVersion)
                .putBoolean("animations", animations)
                .putBoolean("keep_awake", keepAwake)
                .putString("runtime_id", normalizeRuntimePreference(selectedRuntimeId))
                .putString("renderer_id", normalizeRendererPreference(selectedRendererId))
                .apply();
    }

    private void applyKeepAwake() {
        if (keepAwake) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void buildShell() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(7), dp(16), dp(5));
        setContentView(root);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout brandGroup = new LinearLayout(this);
        brandGroup.setOrientation(LinearLayout.VERTICAL);
        brandGroup.setGravity(Gravity.CENTER_VERTICAL);
        TextView brand = text("NEXUS", 15, ACCENT, true);
        brand.setLetterSpacing(0.08f);
        brandGroup.addView(brand, matchWrap());
        TextView edition = text("JAVA EDITION  ·  ANDROID", 8, MUTED, true);
        edition.setLetterSpacing(0.10f);
        brandGroup.addView(edition, matchWrap());
        header.addView(brandGroup, new LinearLayout.LayoutParams(0, dp(34), 1));
        pageTitle = text("INÍCIO", 9, WHITE, true);
        pageTitle.setLetterSpacing(0.08f);
        pageTitle.setPadding(dp(11), dp(7), dp(11), dp(7));
        pageTitle.setBackground(round(Color.rgb(31, 43, 52), 14));
        header.addView(pageTitle);
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(40)));

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));

        nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER);
        nav.setPadding(dp(5), dp(4), dp(5), dp(4));
        GradientDrawable navBackground = round(Color.rgb(20, 23, 30), 19);
        navBackground.setStroke(dp(1), Color.rgb(42, 49, 59));
        nav.setBackground(navBackground);
        String[] names = {"⌂\nInício", "▤\nVersões", "◇\nLoaders", "●\nContas", "⚙\nConfig.", "✦\nMods"};
        String[] descriptions = {"Início", "Versões", "Mod loaders", "Contas", "Configurações", "Mods"};
        for (int i = 0; i < names.length; i++) {
            final int target = i;
            TextView item = text(names[i], 9, MUTED, true);
            item.setGravity(Gravity.CENTER);
            item.setLineSpacing(0f, 0.96f);
            item.setPadding(dp(1), dp(2), dp(1), dp(2));
            item.setLetterSpacing(0.01f);
            item.setContentDescription(descriptions[i]);
            item.setMinHeight(dp(48));
            item.setOnClickListener(v -> showPage(target, true));
            navItems[i] = item;
            nav.addView(item, new LinearLayout.LayoutParams(0, dp(48), 1));
        }
        root.addView(nav, new LinearLayout.LayoutParams(-1, dp(54)));
    }

    private void showPage(int target, boolean animate) {
        target = Math.max(0, Math.min(navItems.length - 1, target));
        if (page == 4 && target != 4) stopGraphicsDiagnostic();
        page = target;
        renderGeneration++;
        String[] titles = {"Início", "Versões", "Mod loaders", "Contas", "Configurações", "Mods"};
        pageTitle.setText(titles[target].toUpperCase(java.util.Locale.ROOT));
        for (int i = 0; i < navItems.length; i++) {
            navItems[i].setTextColor(i == target ? WHITE : MUTED);
            navItems[i].setSelected(i == target);
            navItems[i].setBackground(i == target ? round(Color.rgb(42, 63, 75), 14) : null);
        }
        content.animate().cancel();
        content.removeAllViews();
        installStatusView = null;
        prepareVersionButton = null;
        cancelInstallButton = null;
        runtimeScanButton = null;
        runtimeDiagnosticView = null;
        runtimeInstallButton = null;
        runtimeVersionButton = null;
        downloadLoaderButton = null;
        loaderDownloadStatusView = null;
        modSearchInput = null;
        modSearchStatusView = null;
        modSearchResultsView = null;
        if (target == 0) drawHome();
        else if (target == 1) drawVersions();
        else if (target == 2) drawLoaders();
        else if (target == 3) drawAccounts();
        else if (target == 4) drawSettings();
        else drawMods();
        if (animate && animations) {
            content.setAlpha(0f);
            content.setTranslationY(dp(8));
            content.animate().alpha(1f).translationY(0).setDuration(220)
                    .setInterpolator(new DecelerateInterpolator()).start();
        } else {
            content.setAlpha(1f);
            content.setTranslationY(0);
        }
    }

    private ScrollView pageScroll() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, dp(10), 0, dp(10));
        content.addView(scroll, new LinearLayout.LayoutParams(-1, -1));
        return scroll;
    }

    private LinearLayout column(ScrollView scroll) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(col, new ScrollView.LayoutParams(-1, -2));
        return col;
    }

    private void drawHome() {
        ScrollView s = pageScroll();
        LinearLayout col = column(s);

        FrameLayout hero = new FrameLayout(this);
        hero.setBackground(round(Color.rgb(20, 34, 42), 20));
        hero.setClipToOutline(true);
        PixelBanner artwork = new PixelBanner(this);
        artwork.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(artwork, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout heroCopy = new LinearLayout(this);
        heroCopy.setOrientation(LinearLayout.VERTICAL);
        heroCopy.setGravity(Gravity.BOTTOM);
        heroCopy.setPadding(dp(17), dp(13), dp(17), dp(13));
        TextView eyebrow = text("SEU CENTRO DE JOGO", 9, ACCENT, true);
        eyebrow.setLetterSpacing(0.13f);
        heroCopy.addView(eyebrow, matchWrap());
        TextView headline = text("NEXUS\nLAUNCHER", 23, WHITE, true);
        headline.setLineSpacing(0f, 0.92f);
        heroCopy.addView(headline, matchWrap());
        TextView tagline = text("Minecraft Java no Android, em um só lugar.", 11, Color.rgb(220, 231, 237), false);
        heroCopy.addView(tagline, matchWrap());
        FrameLayout.LayoutParams copyParams = new FrameLayout.LayoutParams(-1, -1, Gravity.BOTTOM | Gravity.START);
        hero.addView(heroCopy, copyParams);

        TextView prototype = text("BUILD EXPERIMENTAL", 8, WHITE, true);
        prototype.setPadding(dp(10), dp(7), dp(10), dp(7));
        prototype.setBackground(round(Color.rgb(28, 42, 49), 16));
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(-2, -2, Gravity.RIGHT | Gravity.TOP);
        badgeParams.setMargins(0, dp(10), dp(10), 0);
        hero.addView(prototype, badgeParams);
        col.addView(hero, margin(new LinearLayout.LayoutParams(-1, dp(132)), 0, 0, 0, 10));

        LinearLayout playRow = new LinearLayout(this);
        playRow.setOrientation(LinearLayout.HORIZONTAL);
        playRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout current = newSurface();
        current.setGravity(Gravity.CENTER_VERTICAL);
        current.setPadding(dp(13), dp(4), dp(10), dp(4));
        TextView currentLabel = text("CONFIGURAÇÃO ATUAL", 9, MUTED, true);
        currentLabel.setSingleLine(true);
        current.addView(currentLabel, matchWrap());
        TextView gameVersion = text(valueOr(selectedGameVersion, "Versão não selecionada"), 14, WHITE, true);
        gameVersion.setSingleLine(true);
        gameVersion.setEllipsize(TextUtils.TruncateAt.END);
        current.addView(gameVersion, matchWrap());
        TextView loaderSummary = text(selectedLoaderLabel() + displayLoaderVersion(), 10, MUTED, false);
        loaderSummary.setSingleLine(true);
        loaderSummary.setEllipsize(TextUtils.TruncateAt.END);
        current.addView(loaderSummary, matchWrap());
        statusText = text("Catálogo · " + catalogMessage, 9, MUTED, false);
        statusText.setSingleLine(true);
        statusText.setEllipsize(TextUtils.TruncateAt.END);
        current.addView(statusText, matchWrap());
        playRow.addView(current, new LinearLayout.LayoutParams(0, dp(74), 1.12f));

        LinearLayout playColumn = new LinearLayout(this);
        playColumn.setOrientation(LinearLayout.VERTICAL);
        playColumn.setGravity(Gravity.CENTER);
        NexusActionButton play = makeButton("▶   JOGAR", ACCENT, INK);
        play.setTextSize(16);
        play.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        play.setMinHeight(dp(54));
        play.setContentDescription("Jogar. Inicia o fluxo experimental vanilla: valida os arquivos, seleciona o runtime verificado e despacha a JVM no processo isolado.");
        play.setOnClickListener(v -> confirmVanillaLaunch());
        // Route touchscreen input explicitly through performClick(). This avoids
        // relying on TextView's default touch-to-click handling on vendor Android builds.
        play.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                v.setPressed(true);
                return true;
            }
            if (action == android.view.MotionEvent.ACTION_UP) {
                v.setPressed(false);
                v.performClick();
                return true;
            }
            if (action == android.view.MotionEvent.ACTION_CANCEL) {
                v.setPressed(false);
                return true;
            }
            return true;
        });
        playColumn.setFocusable(true);
        playColumn.setClickable(true);
        playColumn.setOnClickListener(v -> confirmVanillaLaunch());
        playColumn.addView(play, new LinearLayout.LayoutParams(-1, dp(54)));
        TextView playNote = text("VANILLA EXPERIMENTAL", 8, MUTED, true);
        playNote.setGravity(Gravity.CENTER);
        playNote.setOnClickListener(v -> confirmVanillaLaunch());
        playColumn.addView(playNote, new LinearLayout.LayoutParams(-1, dp(16)));
        LinearLayout.LayoutParams playParams = new LinearLayout.LayoutParams(0, dp(74), 0.88f);
        playParams.setMargins(dp(7), 0, 0, 0);
        playRow.addView(playColumn, playParams);
        col.addView(playRow, margin(matchWrap(), 0, 0, 0, 11));

        // Resumo das preferências: não indica que runtimes/renderizadores já estejam instalados.
        LinearLayout environment = card(col);
        environment.setFocusable(true);
        environment.setClickable(true);
        environment.setContentDescription("Preferências de execução. Toque para abrir configurações.");
        TextView environmentTitle = text("AMBIENTE DE EXECUÇÃO", 9, MUTED, true);
        environmentTitle.setLetterSpacing(0.11f);
        environment.addView(environmentTitle, matchWrap());
        LinearLayout environmentRow = new LinearLayout(this);
        environmentRow.setOrientation(LinearLayout.HORIZONTAL);
        environmentRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout runtimeInfo = new LinearLayout(this);
        runtimeInfo.setOrientation(LinearLayout.VERTICAL);
        TextView runtimeCaption = text("PREFERÊNCIA JAVA", 8, MUTED, true);
        runtimeInfo.addView(runtimeCaption, matchWrap());
        TextView runtimeValue = text("auto".equals(selectedRuntimeId) ? "Automático" : valueOr(selectedRuntimeId, "Automático"), 12, WHITE, true);
        runtimeValue.setSingleLine(true);
        runtimeValue.setEllipsize(TextUtils.TruncateAt.END);
        runtimeInfo.addView(runtimeValue, matchWrap());
        environmentRow.addView(runtimeInfo, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout rendererInfo = new LinearLayout(this);
        rendererInfo.setOrientation(LinearLayout.VERTICAL);
        TextView rendererCaption = text("PREFERÊNCIA DE VÍDEO", 8, MUTED, true);
        rendererInfo.addView(rendererCaption, matchWrap());
        TextView rendererValue = text("auto".equals(selectedRendererId) ? "Automático" : valueOr(selectedRendererId, "Automático"), 12, WHITE, true);
        rendererValue.setSingleLine(true);
        rendererValue.setEllipsize(TextUtils.TruncateAt.END);
        rendererInfo.addView(rendererValue, matchWrap());
        environmentRow.addView(rendererInfo, new LinearLayout.LayoutParams(0, -2, 1));
        environment.addView(environmentRow, margin(matchWrap(), 0, 5, 0, 0));
        environment.setOnClickListener(v -> showPage(4, true));

        TextView setupHeading = text("PREPARAÇÃO DO JOGO", 10, MUTED, true);
        setupHeading.setLetterSpacing(0.12f);
        setupHeading.setPadding(dp(2), dp(2), 0, dp(7));
        col.addView(setupHeading, matchWrap());
        addInstallControls(col, false);

        TextView quickHeading = text("ACESSO RÁPIDO", 10, MUTED, true);
        quickHeading.setLetterSpacing(0.12f);
        quickHeading.setPadding(dp(2), dp(2), 0, dp(7));
        col.addView(quickHeading, matchWrap());
        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickRow.addView(quickTile("▤", "VERSÕES", "Catálogo do jogo", 1), new LinearLayout.LayoutParams(0, dp(76), 1));
        quickRow.addView(quickTile("◇", "MOD LOADERS", "Fabric, Quilt, Forge e NeoForge", 2), margin(new LinearLayout.LayoutParams(0, dp(76), 1), 7, 0, 0, 0));
        col.addView(quickRow, matchWrap());
    }

    private View quickTile(String symbol, String title, String detail, int targetPage) {
        LinearLayout tile = newSurface();
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setPadding(dp(10), dp(8), dp(7), dp(8));
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setContentDescription(title + ". " + detail);
        TextView icon = text(symbol, 21, ACCENT, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(round(Color.rgb(34, 45, 53), 12));
        tile.addView(icon, new LinearLayout.LayoutParams(dp(38), dp(42)));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(9), 0, 0, 0);
        TextView heading = text(title, 11, WHITE, true);
        heading.setSingleLine(true);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(heading, matchWrap());
        TextView sub = text(detail, 9, MUTED, false);
        sub.setMaxLines(2);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(sub, matchWrap());
        tile.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        tile.setOnClickListener(v -> showPage(targetPage, true));
        return tile;
    }

    private void drawVersions() {
        ScrollView s = pageScroll();
        LinearLayout col = column(s);
        LinearLayout box = card(col);
        addText(box, "VERSÕES DO JOGO", 18, WHITE, true);
        addText(box, "Escolha uma versão listada pelo catálogo. A seleção fica salva neste aparelho.", 12, MUTED, false);
        addSpacer(box, 12);
        NexusActionButton choose = actionButton("Selecionar versão");
        choose.setOnClickListener(v -> chooseGameVersion());
        box.addView(choose, matchWrap());
        addSpacer(box, 8);
        addText(box, "Selecionada: " + valueOr(selectedGameVersion, "nenhuma"), 13, WHITE, true);
        addSpacer(box, 6);
        addText(box, catalogMessage, 12, MUTED, false);
        NexusActionButton retry = quietButton("Atualizar lista");
        retry.setOnClickListener(v -> refreshCatalog());
        box.addView(retry, margin(matchWrap(), 0, 8, 0, 0));
        addInstallControls(col, true);
        addSpacer(col, 4);
        LinearLayout note = card(col);
        addText(note, "Sobre esta etapa", 14, WHITE, true);
        addText(note, "A seleção não baixa arquivos nem garante compatibilidade. O resultado depende do cliente de catálogo integrado.", 12, MUTED, false);
    }

    private void addInstallControls(LinearLayout parent, boolean detailed) {
        LinearLayout box = card(parent);
        addText(box, "PREPARAR VANILLA", detailed ? 14 : 12, WHITE, true);
        if (detailed) addText(box,
                "Baixa arquivos oficiais da versão selecionada. Pode consumir vários GB de dados e armazenamento. Não instala loaders e não torna o jogo executável.",
                11, MUTED, false);
        prepareVersionButton = actionButton("Preparar versão selecionada");
        prepareVersionButton.setOnClickListener(v -> confirmPrepareVanilla());
        box.addView(prepareVersionButton, margin(matchWrap(), 0, 6, 0, 0));
        installStatusView = text(installMessage, 11, MUTED, false);
        installStatusView.setMaxLines(3);
        installStatusView.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(installStatusView, margin(matchWrap(), 0, 4, 0, 0));
        cancelInstallButton = quietButton("Cancelar download");
        cancelInstallButton.setOnClickListener(v -> cancelVanillaInstall());
        box.addView(cancelInstallButton, margin(matchWrap(), 0, 4, 0, 0));
        updateInstallControls();
    }

    private void drawLoaders() {
        ScrollView s = pageScroll();
        LinearLayout col = column(s);
        LinearLayout box = card(col);
        addText(box, "MOD LOADERS", 18, WHITE, true);
        addText(box, "Selecione uma família de loader e, se o catálogo responder, uma versão disponível.", 12, MUTED, false);
        addSpacer(box, 10);
        boolean downloadBusy = loaderDownloadInProgress;
        for (int i = 0; i < LOADER_LABELS.length; i++) {
            final int ix = i;
            NexusActionButton b = selectedLoader.equals(LOADER_IDS[i]) ? actionButton(LOADER_LABELS[i] + "  ✓") : quietButton(LOADER_LABELS[i]);
            b.setEnabled(!downloadBusy);
            b.setOnClickListener(v -> {
                if (loaderDownloadInProgress) { toast("Aguarde o download atual terminar."); return; }
                selectedLoader = LOADER_IDS[ix];
                selectedLoaderVersion = "";
                loaderVersions.clear();
                loaderVersionPickerPending = true;
                loaderCatalogMessage = "Consultando catálogo…";
                savePreferences();
                showPage(2, false);
                refreshLoaderVersions();
            });
            box.addView(b, margin(matchWrap(), 0, 4, 0, 0));
        }
        addSpacer(box, 9);
        NexusActionButton pick = actionButton("Versão do loader: " + valueOr(selectedLoaderVersion, "não selecionada"));
        pick.setEnabled(!downloadBusy && CatalogClient.compatibilityMessage(
                selectedGameVersion, selectedLoader) == null);
        pick.setOnClickListener(v -> chooseLoaderVersion());
        box.addView(pick, matchWrap());
        addText(box, loadingLoaderVersions ? "Consultando catálogo…" : loaderMessage(), 12, MUTED, false);
        downloadLoaderButton = actionButton("Baixar loader selecionado");
        if ("optifine".equals(selectedLoader)) {
            downloadLoaderButton.setText("Instalação do OptiFine em integração");
            downloadLoaderButton.setEnabled(false);
        } else {
            downloadLoaderButton.setEnabled(!downloadBusy);
            downloadLoaderButton.setOnClickListener(v -> confirmLoaderDownload());
        }
        box.addView(downloadLoaderButton, margin(matchWrap(), 0, 8, 0, 0));
        loaderDownloadStatusView = text(loaderDownloadMessage, 11, MUTED, false);
        loaderDownloadStatusView.setMaxLines(4);
        loaderDownloadStatusView.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(loaderDownloadStatusView, margin(matchWrap(), 0, 4, 0, 0));
        updateLoaderControls();
        if (loaderDownloadInProgress) {
            synchronized (INSTALL_LOCK) { observedLoaderDownloadToken = activeLoaderDownloadToken; }
            main.removeCallbacks(loaderDownloadPoll);
            main.postDelayed(loaderDownloadPoll, 250L);
        }
        addSpacer(col, 4);
        LinearLayout note = card(col);
        addText(note, "Estado da integração", 14, WHITE, true);
        addText(note, "Fabric/Quilt apenas preparam metadados e bibliotecas; Forge/NeoForge apenas baixam o instalador. OptiFine já aparece no catálogo oficial para Minecraft 1.12.2, mas a instalação do cliente patchado ainda não está implementada. Nenhum desses loaders está habilitado para iniciar o jogo nesta etapa.", 12, MUTED, false);
    }

    private void drawMods() {
        ScrollView scroll = pageScroll();
        LinearLayout col = column(scroll);
        LinearLayout search = card(col);
        addText(search, "BUSCAR MODS", 18, WHITE, true);
        addText(search, "Busque no Modrinth ou no CurseForge pela API oficial. Para CurseForge, configure sua própria chave, guardada localmente neste aparelho.", 11, MUTED, false);
        addSpacer(search, 6);
        modSearchInput = new EditText(this);
        modSearchInput.setSingleLine(true);
        modSearchInput.setHint("Ex.: Create, Sodium, minimap");
        modSearchInput.setTextColor(WHITE);
        modSearchInput.setHintTextColor(MUTED);
        modSearchInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        modSearchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        modSearchInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        modSearchInput.setText(modSearchQuery);
        modSearchInput.setSelection(modSearchInput.length());
        search.addView(modSearchInput, matchWrap());
        Switch selectedFilters = new Switch(this);
        selectedFilters.setText("Filtrar Modrinth pela versão e loader selecionados");
        selectedFilters.setTextColor(WHITE);
        selectedFilters.setChecked(modrinthUseSelectedFilters);
        selectedFilters.setOnCheckedChangeListener((button, checked) -> modrinthUseSelectedFilters = checked);
        search.addView(selectedFilters, margin(matchWrap(), 0, 5, 0, 0));
        addText(search, "Filtro Modrinth: " + (selectedGameVersion.isEmpty() ? "selecione uma versão" : selectedGameVersion)
                + " / " + selectedLoader + ". Os filtros não garantem que exista um arquivo compatível com ambos.", 10, MUTED, false);
        NexusActionButton modrinth = actionButton("Buscar no Modrinth");
        modrinth.setOnClickListener(v -> searchModrinth());
        search.addView(modrinth, margin(matchWrap(), 0, 5, 0, 0));
        NexusActionButton curseforgeSearch = actionButton("Buscar no CurseForge");
        curseforgeSearch.setOnClickListener(v -> searchCurseForge());
        search.addView(curseforgeSearch, margin(matchWrap(), 0, 5, 0, 0));
        NexusActionButton keyButton = quietButton("Configurar chave da API CurseForge");
        keyButton.setOnClickListener(v -> showCurseForgeKeyDialog());
        search.addView(keyButton, margin(matchWrap(), 0, 5, 0, 0));
        NexusActionButton removeKeyButton = quietButton("Remover chave salva");
        removeKeyButton.setOnClickListener(v -> confirmRemoveCurseForgeKey());
        search.addView(removeKeyButton, margin(matchWrap(), 0, 5, 0, 0));
        modSearchInput.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { searchModrinth(); return true; }
            return false;
        });
        NexusActionButton website = quietButton("Abrir pesquisa do CurseForge no site ↗");
        website.setOnClickListener(v -> openCurseForgeSearch());
        search.addView(website, margin(matchWrap(), 0, 5, 0, 0));
        addText(search, "A busca consulta metadados, mas não baixa nem instala mods. Resultados abrem as páginas oficiais.", 10, MUTED, false);

        LinearLayout results = card(col);
        modSearchResultsHeader = text(displayingCurseForge ? "RESULTADOS CURSEFORGE" : "RESULTADOS MODRINTH", 14, WHITE, true);
        results.addView(modSearchResultsHeader, matchWrap());
        modSearchStatusView = text(modSearchMessage, 11, MUTED, false);
        modSearchStatusView.setMaxLines(3);
        modSearchStatusView.setEllipsize(TextUtils.TruncateAt.END);
        results.addView(modSearchStatusView, matchWrap());
        modSearchResultsView = new LinearLayout(this);
        modSearchResultsView.setOrientation(LinearLayout.VERTICAL);
        results.addView(modSearchResultsView, matchWrap());
        renderModSearchResults();
    }

    private void searchModrinth() {
        if (modSearchInProgress) { toast("Aguarde a busca atual terminar."); return; }
        String query = modSearchInput == null ? modSearchQuery : modSearchInput.getText().toString();
        modSearchQuery = query == null ? "" : query.trim();
        if (modSearchQuery.isEmpty()) { toast("Digite o nome de um mod para buscar."); return; }
        if (worker == null || worker.isShutdown()) { toast("A busca não pôde ser iniciada nesta tela."); return; }
        final String requestedQuery = modSearchQuery;
        final String requestedLoader = modrinthUseSelectedFilters ? selectedLoader : null;
        final String requestedVersion = modrinthUseSelectedFilters ? selectedGameVersion : null;
        if (modrinthUseSelectedFilters && (requestedVersion == null || requestedVersion.isEmpty())) {
            toast("Selecione uma versão do Minecraft antes de usar o filtro."); return;
        }
        if (modrinthUseSelectedFilters && !requestedVersion.matches("[0-9]+(?:\\.[0-9]+){1,3}")) {
            toast("O filtro aceita versões numéricas, como 1.20.1."); return;
        }
        final int generation = ++modSearchGeneration;
        modSearchInProgress = true;
        displayingCurseForge = false;
        modSearchMessage = "Buscando no Modrinth…";
        modSearchResults = new ArrayList<>();
        curseForgeResults = new ArrayList<>();
        updateModSearchViews();
        try {
            worker.execute(() -> {
                List<br.com.nexuslauncher.data.ModSearchClient.ModProject> found = null;
                String failure = null;
                try { found = br.com.nexuslauncher.data.ModSearchClient.search(requestedQuery, requestedLoader, requestedVersion); }
                catch (IOException | RuntimeException error) { failure = "Busca indisponível: " + shortError(error); }
                final List<br.com.nexuslauncher.data.ModSearchClient.ModProject> result = found;
                final String errorMessage = failure;
                main.post(() -> {
                    if (isFinishing() || isDestroyed() || generation != modSearchGeneration) return;
                    modSearchInProgress = false;
                    if (errorMessage != null) {
                        modSearchMessage = errorMessage;
                        modSearchResults = new ArrayList<>();
                    } else {
                        modSearchResults = result == null ? new ArrayList<>() : new ArrayList<>(result);
                        modSearchMessage = modSearchResults.isEmpty()
                                ? "Nenhum mod válido encontrado para essa busca."
                                : modSearchResults.size() + " resultado(s). Toque em um para abrir no Modrinth.";
                    }
                    if (page == 5) updateModSearchViews();
                });
            });
        } catch (RuntimeException error) {
            modSearchInProgress = false;
            modSearchMessage = "A busca não pôde ser iniciada: " + shortError(error);
            updateModSearchViews();
        }
    }

    private void searchCurseForge() {
        if (modSearchInProgress) { toast("Aguarde a busca atual terminar."); return; }
        String query = modSearchInput == null ? modSearchQuery : modSearchInput.getText().toString();
        modSearchQuery = query == null ? "" : query.trim();
        if (modSearchQuery.isEmpty()) { toast("Digite o nome de um mod para buscar."); return; }
        if (curseForgeSessionKey == null) {
            try {
                if (curseForgeKeyStore == null || !curseForgeKeyStore.hasKey()) {
                    modSearchMessage = "Configure sua chave CurseForge oficial para buscar pela API.";
                    displayingCurseForge = true;
                    curseForgeResults = new ArrayList<>();
                    updateModSearchViews();
                    toast("Configure sua chave da API CurseForge primeiro.");
                    return;
                }
            } catch (IOException error) {
                displayingCurseForge = true;
                modSearchMessage = "Armazenamento seguro indisponível; informe a chave para esta sessão.";
                curseForgeResults = new ArrayList<>();
                updateModSearchViews();
                toast("Armazenamento seguro indisponível. Informe a chave para esta sessão.");
                return;
            }
        }
        if (worker == null || worker.isShutdown()) { toast("A busca não pôde ser iniciada nesta tela."); return; }
        final String requestedQuery = modSearchQuery;
        final String sessionKey = curseForgeSessionKey;
        final int generation = ++modSearchGeneration;
        modSearchInProgress = true;
        displayingCurseForge = true;
        modSearchMessage = "Buscando no CurseForge…";
        modSearchResults = new ArrayList<>();
        curseForgeResults = new ArrayList<>();
        updateModSearchViews();
        try {
            worker.execute(() -> {
                List<CurseForgeApiClient.ModProject> found = null;
                String failure = null;
                try {
                    String key = sessionKey != null ? sessionKey : curseForgeKeyStore.load();
                    if (key == null) throw new IOException("Configure sua chave CurseForge primeiro");
                    found = CurseForgeApiClient.search(requestedQuery, key);
                } catch (IOException | RuntimeException error) {
                    failure = "Busca CurseForge indisponível: " + shortError(error);
                }
                final List<CurseForgeApiClient.ModProject> result = found;
                final String errorMessage = failure;
                main.post(() -> {
                    if (isFinishing() || isDestroyed() || generation != modSearchGeneration) return;
                    modSearchInProgress = false;
                    if (errorMessage != null) {
                        modSearchMessage = errorMessage;
                        curseForgeResults = new ArrayList<>();
                    } else {
                        curseForgeResults = result == null ? new ArrayList<>() : new ArrayList<>(result);
                        modSearchMessage = curseForgeResults.isEmpty()
                                ? "Nenhum mod válido encontrado para essa busca."
                                : curseForgeResults.size() + " resultado(s). Toque em um para abrir no CurseForge oficial.";
                    }
                    if (page == 5) updateModSearchViews();
                });
            });
        } catch (RuntimeException error) {
            modSearchInProgress = false;
            modSearchMessage = "A busca não pôde ser iniciada.";
            updateModSearchViews();
        }
    }

    private void updateModSearchViews() {
        if (modSearchResultsHeader != null)
            modSearchResultsHeader.setText(displayingCurseForge ? "RESULTADOS CURSEFORGE" : "RESULTADOS MODRINTH");
        if (modSearchStatusView != null)
            modSearchStatusView.setText(modSearchInProgress
                    ? (displayingCurseForge ? "Buscando no CurseForge…" : "Buscando no Modrinth…") : modSearchMessage);
        renderModSearchResults();
    }

    private void renderModSearchResults() {
        if (modSearchResultsView == null) return;
        modSearchResultsView.removeAllViews();
        if (displayingCurseForge) {
            for (CurseForgeApiClient.ModProject project : curseForgeResults) {
                LinearLayout item = new LinearLayout(this);
                item.setOrientation(LinearLayout.VERTICAL);
                item.setPadding(dp(10), dp(7), dp(10), dp(7));
                item.setBackground(round(Color.rgb(31, 35, 43), 12));
                TextView title = text(project.title, 13, ACCENT, true);
                title.setSingleLine(true);
                title.setEllipsize(TextUtils.TruncateAt.END);
                item.addView(title, matchWrap());
                if (!project.description.isEmpty()) {
                    TextView description = text(project.description, 10, MUTED, false);
                    description.setMaxLines(2);
                    description.setEllipsize(TextUtils.TruncateAt.END);
                    item.addView(description, matchWrap());
                }
                item.setFocusable(true);
                item.setClickable(true);
                item.setContentDescription(project.title + ". Abrir página oficial no CurseForge.");
                item.setOnClickListener(v -> {
                    try { openOfficialUrl(CurseForgeApiClient.projectUrl(project), "www.curseforge.com"); }
                    catch (IOException error) { toast("Link oficial inválido."); }
                });
                modSearchResultsView.addView(item, margin(matchWrap(), 0, 5, 0, 0));
            }
            return;
        }
        for (br.com.nexuslauncher.data.ModSearchClient.ModProject project : modSearchResults) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(dp(10), dp(7), dp(10), dp(7));
            item.setBackground(round(Color.rgb(31, 35, 43), 12));
            TextView title = text(project.title, 13, ACCENT, true);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            item.addView(title, matchWrap());
            if (!project.description.isEmpty()) {
                TextView description = text(project.description, 10, MUTED, false);
                description.setMaxLines(2);
                description.setEllipsize(TextUtils.TruncateAt.END);
                item.addView(description, matchWrap());
            }
            item.setFocusable(true);
            item.setClickable(true);
            item.setContentDescription(project.title + ". Abrir projeto no Modrinth.");
            item.setOnClickListener(v -> {
                try { openOfficialUrl(br.com.nexuslauncher.data.ModSearchClient.projectUrl(project), "modrinth.com"); }
                catch (IOException error) { toast("Link oficial inválido."); }
            });
            modSearchResultsView.addView(item, margin(matchWrap(), 0, 5, 0, 0));
        }
    }

    private void showCurseForgeKeyDialog() {
        final EditText keyInput = new EditText(this);
        keyInput.setSaveEnabled(false);
        keyInput.setSingleLine(true);
        keyInput.setHint("Cole sua chave oficial aqui");
        keyInput.setTextColor(WHITE);
        keyInput.setHintTextColor(MUTED);
        styleInput(keyInput);
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        keyInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4096)});
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Chave da API CurseForge")
                .setMessage("Use somente uma chave obtida oficialmente no CurseForge for Studios. O app não cria nem solicita chaves; ao buscar, envia a chave apenas por HTTPS no cabeçalho x-api-key para api.curseforge.com. Ela não vai ao GitHub e, se salva, fica criptografada no armazenamento local protegido do Android.")
                .setView(keyInput)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Salvar com segurança", null)
                .create();
        dialog.setOnShowListener(ignored -> {
            styleDialog(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String supplied = keyInput.getText().toString();
            keyInput.setText("");
            final String validated;
            try { validated = CurseForgeApiClient.validateApiKey(supplied); }
            catch (IOException invalid) { toast("Chave vazia ou inválida. Nada foi enviado."); return; }
            try {
                if (curseForgeKeyStore == null) throw new IOException("secure storage unavailable");
                curseForgeKeyStore.save(validated);
            } catch (IOException | RuntimeException error) {
                showStyledDialog(new AlertDialog.Builder(this)
                        .setTitle("Armazenamento seguro indisponível")
                        .setMessage("A chave não foi salva. Você pode usá-la apenas nesta sessão; ela não será gravada e pode ser esquecida se o app for fechado ou a tela recriada.")
                        .setNegativeButton("Cancelar", null)
                        .setPositiveButton("Usar só nesta sessão", (fallbackDialog, which) -> {
                            curseForgeSessionKey = validated;
                            dialog.dismiss();
                            toast("Chave disponível só nesta sessão; não foi salva.");
                        }).create());
                return;
            }
            curseForgeSessionKey = null;
            toast("Chave salva no armazenamento seguro deste aparelho.");
            dialog.dismiss();
            });
        });
        dialog.show();
    }

    private void confirmRemoveCurseForgeKey() {
        showStyledDialog(new AlertDialog.Builder(this)
                .setTitle("Remover chave CurseForge?")
                .setMessage("A chave criptografada e a chave correspondente do Android Keystore serão removidas deste aparelho.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Remover", (dialog, which) -> {
                    curseForgeSessionKey = null;
                    try {
                        if (curseForgeKeyStore != null) curseForgeKeyStore.clear();
                        toast("Chave local removida.");
                    } catch (IOException | RuntimeException error) {
                        toast("Não foi possível confirmar a remoção completa da chave.");
                    }
                }).create());
    }

    private void openCurseForgeSearch() {
        String query = modSearchInput == null ? modSearchQuery : modSearchInput.getText().toString();
        query = query == null ? "" : query.trim();
        if (query.isEmpty() || query.length() > 100) { toast("Digite uma busca de até 100 caracteres."); return; }
        for (int i = 0; i < query.length(); i++) {
            if (Character.isISOControl(query.charAt(i))) { toast("A busca contém caracteres inválidos."); return; }
        }
        modSearchQuery = query;
        try {
            String encoded = java.net.URLEncoder.encode(query, "UTF-8");
            openOfficialUrl("https://www.curseforge.com/minecraft/search?class=mc-mods&page=1&pageSize=20&search=" + encoded,
                    "www.curseforge.com");
        } catch (java.io.UnsupportedEncodingException error) {
            toast("Não foi possível preparar a busca.");
        } catch (IOException error) {
            toast("Não foi possível abrir o link oficial do CurseForge.");
        }
    }

    private void openOfficialUrl(String address, String expectedHost) throws IOException {
        android.net.Uri uri = android.net.Uri.parse(address);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || !expectedHost.equalsIgnoreCase(uri.getHost()))
            throw new IOException("Refusing untrusted external URL");
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (android.content.ActivityNotFoundException error) {
            toast("Nenhum navegador disponível para abrir o site oficial.");
        }
    }

    private void drawAccounts() {
        ScrollView scroll = pageScroll();
        LinearLayout col = column(scroll);

        if (accountSignInUi != null) col.addView(accountSignInUi.createView(col), margin(matchWrap(), 0, 0, 0, 10));

        LinearLayout custom = card(col);
        addText(custom, "SERVIDORES PERSONALIZADOS", 16, WHITE, true);
        addText(custom, "Cadastre endereços HTTPS para Auth Server/Yggdrasil. A autenticação e integração Authlib ainda não estão implementadas.", 12, MUTED, false);
        NexusActionButton addServer = quietButton("Adicionar servidor");
        addServer.setOnClickListener(v -> addCustomAuthServer());
        custom.addView(addServer, margin(matchWrap(), 0, 7, 0, 0));
        try {
            org.json.JSONArray servers = new CustomAuthServers(this).list();
            for (int i = 0; i < servers.length(); i++) {
                org.json.JSONObject server = servers.optJSONObject(i);
                if (server != null) addText(custom, server.optString("name") + " — " + server.optString("url"), 12, WHITE, false);
            }
        } catch (IllegalStateException error) { addText(custom, "Não foi possível ler os servidores salvos.", 12, MUTED, false); }

        LinearLayout offline = card(col);
        addText(offline, "OFFLINE", 16, WHITE, true);
        addText(offline, "Perfil local salvo neste aparelho. Não autentica, não conecta a servidores e não inicia o jogo.", 12, MUTED, false);
        OfflineAccountStore.Profile selected = offlineAccounts.getSelectedProfile();
        addSpacer(offline, 6);
        addText(offline, "Selecionado: " + (selected == null ? "nenhum perfil" : selected.name), 14, ACCENT, true);
        NexusActionButton create = actionButton("Criar perfil Offline");
        create.setOnClickListener(v -> editOfflineProfile(null));
        offline.addView(create, margin(matchWrap(), 0, 7, 0, 0));

        List<OfflineAccountStore.Profile> profiles = offlineAccounts.getProfiles();
        if (profiles.isEmpty()) {
            addText(offline, "Ainda não há perfis salvos.", 11, MUTED, false);
        } else {
            addSpacer(offline, 8);
            addText(offline, "PERFIS SALVOS", 10, MUTED, true);
            for (OfflineAccountStore.Profile profile : profiles) {
                boolean isSelected = selected != null && selected.id.equals(profile.id);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(9), dp(5), dp(4), dp(5));
                row.setBackground(round(Color.rgb(31, 35, 43), 12));
                android.widget.ImageView head = new android.widget.ImageView(this);
                head.setContentDescription("Ícone do perfil offline de " + profile.name);
                accountSignInUi.showOfflineHead(head);
                LinearLayout.LayoutParams headParams = new LinearLayout.LayoutParams(dp(36), dp(36));
                headParams.rightMargin = dp(8);
                row.addView(head, headParams);
                TextView name = text(profile.name + (isSelected ? "  ·  ATIVO" : ""), 13, WHITE, true);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(name, new LinearLayout.LayoutParams(0, dp(42), 1));
                NexusActionButton select = quietButton(isSelected ? "Ativo" : "Selecionar");
                select.setEnabled(!isSelected);
                select.setTextSize(11);
                select.setMinHeight(dp(48));
                select.setOnClickListener(v -> {
                    if (offlineAccounts.selectProfile(profile.id)) showPage(3, false);
                    else toast("Não foi possível salvar a seleção do perfil.");
                });
                row.addView(select, new LinearLayout.LayoutParams(-2, dp(40)));
                NexusActionButton edit = quietButton("Editar");
                edit.setTextSize(11);
                edit.setMinHeight(dp(38));
                edit.setOnClickListener(v -> editOfflineProfile(profile.id));
                LinearLayout.LayoutParams editParams = new LinearLayout.LayoutParams(-2, dp(40));
                editParams.setMargins(dp(4), 0, 0, 0);
                row.addView(edit, editParams);
                offline.addView(row, margin(matchWrap(), 0, 5, 0, 0));
                addText(offline, "UUID offline local: " + profile.getOfflineUuid(), 9, MUTED, false);
            }
        }
        addText(offline, "Nome permitido: 3–16 caracteres ASCII (A–Z, a–z, 0–9 e _).", 11, MUTED, false);
    }

    private void addCustomAuthServer() {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), dp(4), dp(20), 0);
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Nome do servidor");
        styleInput(name);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(80)});
        fields.addView(name, matchWrap());
        EditText url = new EditText(this);
        url.setSingleLine(true);
        url.setHint("https://servidor.exemplo");
        styleInput(url);
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        url.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2048)});
        fields.addView(url, matchWrap());
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Adicionar servidor de autenticação")
                .setMessage("Somente cadastro local. Não coloque senhas nem tokens na URL; login ainda não disponível.")
                .setView(fields).setPositiveButton("Salvar", null).setNegativeButton("Cancelar", null).create();
        dialog.setOnShowListener(ignored -> {
            styleDialog(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                new CustomAuthServers(this).add(name.getText().toString(), url.getText().toString());
                dialog.dismiss();
                showPage(3, false);
            } catch (IllegalArgumentException error) { toast(error.getMessage()); }
              catch (IllegalStateException error) { toast("Não foi possível salvar o servidor."); }
            });
        });
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private void editOfflineProfile(String profileId) {
        OfflineAccountStore.Profile existing = null;
        if (profileId != null) {
            for (OfflineAccountStore.Profile profile : offlineAccounts.getProfiles()) {
                if (profile.id.equals(profileId)) { existing = profile; break; }
            }
            if (existing == null) { toast("Perfil não encontrado."); showPage(3, false); return; }
        }
        final String existingId = existing == null ? null : existing.id;
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("Nome do jogador");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        styleInput(input);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(16)});
        input.setText(existing == null ? "" : existing.name);
        input.setSelection(input.length());
        input.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout holder = new LinearLayout(this);
        holder.setPadding(dp(20), dp(4), dp(20), 0);
        holder.addView(input, matchWrap());

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(existingId == null ? "Novo perfil Offline" : "Editar perfil Offline")
                .setMessage("Somente nome de jogador; sem senha ou token.")
                .setView(holder)
                .setPositiveButton("Salvar", null)
                .setNegativeButton("Cancelar", null)
                .create();
        dialog.setOnShowListener(ignored -> {
            styleDialog(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = input.getText().toString();
            try {
                if (existingId == null) offlineAccounts.createProfile(name);
                else offlineAccounts.renameProfile(existingId, name);
                dialog.dismiss();
                showPage(3, false);
            } catch (IllegalArgumentException error) {
                input.setError(error.getMessage());
            } catch (IllegalStateException error) {
                toast(error.getMessage() == null ? "Falha ao salvar o perfil local." : error.getMessage());
            }
            });
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

    private void drawSettings() {
        ScrollView s = pageScroll();
        LinearLayout col = column(s);
        LinearLayout box = card(col);
        addText(box, "PREFERÊNCIAS", 18, WHITE, true);
        addText(box, "As opções abaixo são armazenadas localmente.", 12, MUTED, false);
        addSpacer(box, 9);
        Switch anim = new Switch(this);
        anim.setText("Animações da interface");
        anim.setTextColor(WHITE);
        anim.setTextSize(14);
        anim.setChecked(animations);
        anim.setOnCheckedChangeListener((button, checked) -> { animations = checked; savePreferences(); });
        box.addView(anim, matchWrap());
        Switch awake = new Switch(this);
        awake.setText("Manter tela ligada");
        awake.setTextColor(WHITE);
        awake.setTextSize(14);
        awake.setChecked(keepAwake);
        awake.setOnCheckedChangeListener((button, checked) -> {
            keepAwake = checked;
            applyKeepAwake();
            savePreferences();
        });
        box.addView(awake, margin(matchWrap(), 0, 5, 0, 0));
        addRuntimeAndRendererSelection(col);
        addRuntimeDiagnostics(col);
        LinearLayout setupCard = card(col);
        addText(setupCard, "PREPARAÇÃO INICIAL", 14, WHITE, true);
        addText(setupCard, "Reabra a tela de preparação para tentar novamente os runtimes que falharam. Os runtimes já autenticados serão revalidados e não serão baixados novamente.", 11, MUTED, false);
        NexusActionButton repeatSetup = quietButton("Reabrir preparação de runtimes");
        repeatSetup.setOnClickListener(v -> showStyledDialog(new AlertDialog.Builder(this)
                .setTitle("Reabrir preparação?")
                .setMessage("O launcher vai verificar os recibos protegidos e poderá baixar os runtimes Java que ainda faltam. Isso usa internet e armazenamento.")
                .setPositiveButton("Reabrir", (dialog, which) -> {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putBoolean("first_run_setup_complete", false).apply();
                    startActivity(new Intent(this, LauncherBootstrapActivity.class));
                    finish();
                })
                .setNegativeButton("Cancelar", null).create()));
        setupCard.addView(repeatSetup, margin(matchWrap(), 0, 8, 0, 0));
        addGraphicsDiagnostics(col);
        addSpacer(col, 4);
        LinearLayout about = card(col);
        addText(about, "Nexus Launcher · 0.1.0", 14, WHITE, true);
        addText(about, "A instalação e validação dos runtimes Android ARM64 está em desenvolvimento. A ponte completa de JVM, renderizadores, áudio e janela ainda não está validada para iniciar Minecraft.", 12, MUTED, false);
    }

    private void addRuntimeAndRendererSelection(LinearLayout parent) {
        LinearLayout box = card(parent);
        addText(box, "RUNTIME E RENDERIZADOR", 15, WHITE, true);
        addText(box, "Escolha o Java preferido e o backend gráfico desejado. O runtime escolhido só será usado se estiver autenticado, compatível e corresponder à versão Java exigida pelo Minecraft.", 11, MUTED, false);

        NexusActionButton runtimeChoice = quietButton(runtimePreferenceLabel());
        runtimeChoice.setOnClickListener(v -> showRuntimePreferenceDialog());
        box.addView(runtimeChoice, margin(matchWrap(), 0, 7, 0, 0));

        NexusActionButton rendererChoice = quietButton(rendererPreferenceLabel());
        rendererChoice.setOnClickListener(v -> showRendererPreferenceDialog());
        box.addView(rendererChoice, margin(matchWrap(), 0, 5, 0, 0));

        addText(box, "RENDERIZADORES INCLUÍDOS", 10, ACCENT, true);
        addText(box, "Holy GL4ES, MobileGlues e Zink (Mesa/Kopper) — bibliotecas ARM64 empacotadas no APK e conectadas ao backend GLFW Android.", 10, WHITE, false);
        addText(box, "LTW não se aplica ao pipeline LWJGL2 atual (ele requer LWJGL3); por isso permanece indisponível para esta versão do jogo.", 10, MUTED, false);
        addText(box, "Automático usa Holy GL4ES. A seleção explícita é aplicada ao caminho de inicialização atual e falha de forma controlada se a biblioteca do renderer não estiver presente.", 10, MUTED, false);
    }

    private String runtimePreferenceLabel() {
        if ("auto".equals(selectedRuntimeId)) return "Runtime Java: Automático (recomendado)";
        for (RuntimeRegistry.Entry entry : runtimeEntries) {
            if (entry != null && selectedRuntimeId.equals(entry.id)) {
                return "Runtime Java: Java " + entry.javaMajor + " · " + entry.id;
            }
        }
        return "Runtime Java: Selecionado, aguardando diagnóstico";
    }

    private String rendererPreferenceLabel() {
        return "Renderizador preferido: " + rendererLabel(selectedRendererId);
    }

    private void showRuntimePreferenceDialog() {
        if (!runtimeScanComplete && !runtimeScanInProgress) {
            refreshRuntimeDiagnostics();
            Toast.makeText(this, "Atualizando a lista de runtimes. Abra esta opção novamente quando a verificação terminar.", Toast.LENGTH_LONG).show();
            return;
        }
        if (runtimeScanInProgress) {
            Toast.makeText(this, "Aguarde a verificação dos runtimes terminar.", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<String> ids = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        ids.add("auto");
        labels.add("Automático — escolher runtime verificado conforme a versão do Minecraft");
        for (RuntimeRegistry.Entry entry : runtimeEntries) {
            if (entry == null || !entry.validatedForUse || !entry.deviceCompatible) continue;
            ids.add(entry.id);
            labels.add("Java " + entry.javaMajor + " — " + entry.id);
        }
        if (ids.size() == 1) {
            showStyledDialog(new AlertDialog.Builder(this)
                    .setTitle("Runtime Java")
                    .setMessage("Nenhum runtime autenticado e compatível foi encontrado. Use Atualizar diagnóstico e conclua a instalação antes de selecionar um Java específico.")
                    .setPositiveButton("Entendi", null).create());
            return;
        }
        int selected = Math.max(0, ids.indexOf(selectedRuntimeId));
        new AlertDialog.Builder(this).setTitle("Selecionar runtime Java")
                .setSingleChoiceItems(labels.toArray(new String[0]), selected, (dialog, which) -> {
                    selectedRuntimeId = ids.get(which);
                    savePreferences();
                    dialog.dismiss();
                    drawSettings();
                }).setNegativeButton("Cancelar", null).show();
    }

    private void showRendererPreferenceDialog() {
        final String[] ids = {"auto", "holy_gl4es", "ltw", "zink", "mobileglues"};
        final String[] labels = {
                "Automático — usa Holy GL4ES disponível",
                "Holy GL4ES — INSTALADO (ARM64)",
                "LTW — requer LWJGL3 (não aplicável ao pipeline atual)",
                "Zink (Vulkan/Mesa/Kopper) — INSTALADO (empacotado)",
                "MobileGlues — INSTALADO (empacotado)"
        };
        int selected = Math.max(0, java.util.Arrays.asList(ids).indexOf(selectedRendererId));
        new AlertDialog.Builder(this).setTitle("Renderizador do Minecraft")
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    String requested = ids[which];
                    if ("ltw".equals(requested)) {
                        Toast.makeText(this,
                                "LTW requer LWJGL3 e não se aplica ao pipeline LWJGL2 atual"
                                        + " (Minecraft 1.12.2). A preferência atual foi mantida.",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    selectedRendererId = requested;
                    savePreferences();
                    dialog.dismiss();
                    drawSettings();
                    Toast.makeText(this,
                            "Renderizador selecionado: " + rendererLabel(requested)
                                    + ("auto".equals(requested) ? " (Holy GL4ES disponível)." : "."),
                            Toast.LENGTH_SHORT).show();
                }).setNegativeButton("Cancelar", null).show();
    }

    private static String rendererLabel(String id) {
        if ("holy_gl4es".equals(id)) return "Holy GL4ES";
        if ("ltw".equals(id)) return "LTW";
        if ("zink".equals(id)) return "Zink";
        if ("mobileglues".equals(id)) return "MobileGlues";
        return "Automático";
    }

    private static String normalizeRuntimePreference(String value) {
        if (value == null || "auto".equals(value)) return "auto";
        if (value.matches("nexus-pojav-java-(8|17|21|25)-arm64-v1")) return value;
        return "auto";
    }

    private static String normalizeRendererPreference(String value) {
        // Only packaged renderers have a complete launch path in this revision.
        // Unsupported legacy preferences must never silently appear as active.
        if ("holy_gl4es".equals(value) || "mobileglues".equals(value) || "zink".equals(value)) {
            return value;
        }
        return "auto";
    }

    private void addRuntimeDiagnostics(LinearLayout parent) {
        LinearLayout box = card(parent);
        addText(box, "DIAGNÓSTICO DE RUNTIMES", 15, WHITE, true);
        addText(box, "Mostra Java 8/17/21/25, instala pacotes oficiais ARM64, permite selecionar e revalidar o runtime. A validação local não comprova que o Minecraft possa iniciar.", 11, MUTED, false);
        runtimeScanButton = quietButton(runtimeScanInProgress ? "Verificando runtimes…" : "Atualizar diagnóstico");
        runtimeScanButton.setEnabled(!runtimeScanInProgress);
        runtimeScanButton.setOnClickListener(v -> refreshRuntimeDiagnostics());
        box.addView(runtimeScanButton, margin(matchWrap(), 0, 6, 0, 0));
        runtimeInstallButton = quietButton("Instalar runtime (URL + SHA-256)");
        runtimeInstallButton.setEnabled(!runtimeInstallInProgress);
        runtimeInstallButton.setOnClickListener(v -> showRuntimeInstallDialog());
        box.addView(runtimeInstallButton, margin(matchWrap(), 0, 6, 0, 0));
        runtimeOfficialInstallButton = quietButton("Instalar Java oficial (8 / 17 / 21 / 25)");
        runtimeOfficialInstallButton.setOnClickListener(v -> showOfficialRuntimeInstallDialog());
        box.addView(runtimeOfficialInstallButton, margin(matchWrap(), 0, 6, 0, 0));
        runtimeVersionButton = quietButton("Testar java -version (runtime verificado)");
        runtimeVersionButton.setEnabled(!runtimeVersionCheckInProgress);
        runtimeVersionButton.setOnClickListener(v -> runJavaVersionCheck());
        box.addView(runtimeVersionButton, margin(matchWrap(), 0, 5, 0, 0));
        runtimeDiagnosticView = text(runtimeStatusText(), 11, MUTED, false);
        runtimeDiagnosticView.setMaxLines(32);
        runtimeDiagnosticView.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(runtimeDiagnosticView, margin(matchWrap(), 0, 5, 0, 0));
    }

    /** Adds an opt-in EGL/GL4ES smoke test. This is not a Minecraft renderer. */
    private void addGraphicsDiagnostics(LinearLayout parent) {
        LinearLayout box = card(parent);
        addText(box, "DIAGNÓSTICO GRÁFICO", 15, WHITE, true);
        addText(box,
                "Teste experimental: cria uma superfície Android, contexto EGL/GLES2 e apresenta um quadro de cor. Não inicia Minecraft nem conecta a JVM/LWJGL.",
                11, MUTED, false);
        graphicsToggleButton = quietButton("Iniciar teste EGL/GL4ES");
        graphicsToggleButton.setOnClickListener(v -> {
            if (graphicsSurface == null) startGraphicsDiagnostic(box);
            else stopGraphicsDiagnostic();
        });
        box.addView(graphicsToggleButton, margin(matchWrap(), 0, 6, 0, 0));
        graphicsDiagnosticView = text("Teste não iniciado. Use somente para diagnóstico.", 11, MUTED, false);
        graphicsDiagnosticView.setMaxLines(8);
        graphicsDiagnosticView.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(graphicsDiagnosticView, margin(matchWrap(), 0, 5, 0, 0));
    }

    private void startGraphicsDiagnostic(final LinearLayout container) {
        if (graphicsSurface != null || isFinishing() || isDestroyed()) return;
        final TextView status = graphicsDiagnosticView;
        try {
            final GameWindowSurface surface = new GameWindowSurface(this, message -> {
                if (graphicsDiagnosticView == status && status != null && page == 4)
                    status.setText(message);
            });
            graphicsSurface = surface;
            surface.setContentDescription("Superfície temporária do teste gráfico EGL; não é o jogo.");
            container.addView(surface, margin(new LinearLayout.LayoutParams(-1, dp(110)), 0, 6, 0, 0));
            if (graphicsToggleButton != null) graphicsToggleButton.setText("Encerrar teste gráfico");
            if (status != null) status.setText("Criando EGL e verificando o GL4ES empacotado…");
        } catch (RuntimeException error) {
            graphicsSurface = null;
            if (status != null) status.setText("Não foi possível iniciar o teste: " + shortError(error));
        }
    }

    private void stopGraphicsDiagnostic() {
        GameWindowSurface active = graphicsSurface;
        graphicsSurface = null;
        if (active != null) {
            try { active.release(); }
            catch (RuntimeException error) {
                if (graphicsDiagnosticView != null)
                    graphicsDiagnosticView.setText("Falha ao encerrar o diagnóstico EGL: " + shortError(error));
            }
            if (active.getParent() instanceof ViewGroup)
                ((ViewGroup) active.getParent()).removeView(active);
        }
        if (graphicsToggleButton != null) graphicsToggleButton.setText("Iniciar teste EGL/GL4ES");
        if (graphicsDiagnosticView != null && active != null)
            graphicsDiagnosticView.setText("Teste encerrado. Nenhum processo de jogo foi iniciado.");
    }

    private void refreshRuntimeDiagnostics() {
        if (runtimeScanInProgress || isFinishing() || isDestroyed()) return;
        try {
            if (runtimeManager == null)
                runtimeManager = new RuntimeManager(this, new File(getFilesDir(), "runtimes"));
        } catch (IOException | RuntimeException error) {
            runtimeScanComplete = false;
            runtimeScanMessage = "Não foi possível abrir o registro local: " + shortError(error);
            updateRuntimeControls();
            return;
        }
        runtimeScanInProgress = true;
        runtimeScanMessage = "Procurando Java 8, 17, 21 e 25 no armazenamento privado…";
        final int generation = ++runtimeScanGeneration;
        final RuntimeManager manager = runtimeManager;
        updateRuntimeControls();
        try {
            runtimeScanOperation = manager.refreshAsync(MAIN_EXECUTOR,
                    new RuntimeRefreshCallback(this, manager, generation));
        } catch (RuntimeException error) {
            runtimeScanInProgress = false;
            runtimeScanComplete = false;
            runtimeScanOperation = null;
            runtimeScanMessage = "A varredura não pôde ser iniciada: " + shortError(error);
            updateRuntimeControls();
        }
    }

    private void onRuntimeRefreshComplete(RuntimeManager manager, int generation,
            List<RuntimeRegistry.Entry> result, Exception error) {
        if (isFinishing() || isDestroyed() || manager != runtimeManager
                || generation != runtimeScanGeneration) return;
        runtimeScanOperation = null;
        runtimeScanInProgress = false;
        if (error != null) {
            runtimeScanComplete = false;
            runtimeScanMessage = "A varredura falhou: " + shortError(error);
        } else {
            runtimeEntries.clear();
            if (result != null) runtimeEntries.addAll(result);
            runtimeScanComplete = true;
            runtimeScanMessage = "Varredura local concluída; descoberta não autentica instalação.";
        }
        updateRuntimeControls();
    }

    private void updateRuntimeControls() {
        if (runtimeScanButton != null) {
            runtimeScanButton.setEnabled(!runtimeScanInProgress);
            runtimeScanButton.setText(runtimeScanInProgress ? "Verificando runtimes…" : "Atualizar diagnóstico");
        }
        if (runtimeInstallButton != null) {
            runtimeInstallButton.setEnabled(!runtimeInstallInProgress);
            runtimeInstallButton.setText(runtimeInstallInProgress ? "Instalando runtime…" : "Instalar runtime manual (URL + SHA-256)");
        }
        if (runtimeOfficialInstallButton != null) {
            runtimeOfficialInstallButton.setEnabled(!runtimeInstallInProgress);
            runtimeOfficialInstallButton.setText(runtimeInstallInProgress ? "Instalando Java oficial…" : "Instalar Java oficial (8 / 17 / 21 / 25)");
        }
        if (runtimeVersionButton != null) {
            runtimeVersionButton.setEnabled(!runtimeVersionCheckInProgress);
            runtimeVersionButton.setText(runtimeVersionCheckInProgress ? "Executando java -version…" : "Testar java -version (runtime verificado)");
        }
        if (runtimeDiagnosticView != null) runtimeDiagnosticView.setText(runtimeStatusText());
    }

    private String runtimeStatusText() {
        StringBuilder status = new StringBuilder(runtimeDiagnostics());
        String receiptError = runtimeManager == null ? null : runtimeManager.receiptProtectionError();
        if (receiptError != null) {
            String detail = receiptError.replace('\n', ' ').replace('\r', ' ').trim();
            if (detail.length() > 180) detail = detail.substring(0, 177) + "…";
            status.append("\n\nRECIBOS: proteção do Android Keystore indisponível (")
                    .append(detail)
                    .append("); os runtimes valem somente nesta sessão e precisarão ser recuperados/reinstalados na próxima abertura.");
        }
        if (runtimeInstallMessage != null && runtimeInstallMessage.length() > 0) {
            status.append("\n\nINSTALAÇÃO: ").append(runtimeInstallMessage);
        }
        if (runtimeVersionCheckInProgress) {
            status.append("\nVERIFICAÇÃO: executando java -version no processo isolado…");
        }
        return status.toString();
    }

    private void showRuntimeInstallDialog() {
        if (runtimeInstallInProgress || isFinishing() || isDestroyed()) return;
        try {
            if (runtimeManager == null) runtimeManager = new RuntimeManager(this, new File(getFilesDir(), "runtimes"));
        } catch (IOException | RuntimeException error) {
            runtimeInstallMessage = "Não foi possível abrir o registro local: " + shortError(error);
            updateRuntimeControls();
            return;
        }
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        form.setPadding(pad, pad / 2, pad, 0);
        final EditText urlField = new EditText(this);
        urlField.setHint("URL HTTPS do pacote ZIP (OpenJDK-style ARM64)");
        urlField.setSingleLine(true);
        form.addView(urlField);
        final EditText digestField = new EditText(this);
        digestField.setHint("SHA-256 do pacote (hex, 64 caracteres)");
        digestField.setSingleLine(true);
        form.addView(digestField);
        final EditText idField = new EditText(this);
        idField.setHint("ID do runtime (ex.: java8-arm64)");
        idField.setSingleLine(true);
        form.addView(idField);
        final EditText majorField = new EditText(this);
        majorField.setHint("Versão Java exigida (8, 17, 21 ou 25)");
        majorField.setSingleLine(true);
        majorField.setInputType(InputType.TYPE_CLASS_NUMBER);
        form.addView(majorField);
        final EditText rootField = new EditText(this);
        rootField.setHint("Pasta raiz dentro do ZIP (opcional)");
        rootField.setSingleLine(true);
        form.addView(rootField);
        showStyledDialog(new AlertDialog.Builder(this)
                .setTitle("Instalar runtime Java ARM64")
                .setMessage("O pacote precisa ser um ZIP com release, bin/java, libjvm.so e libjli.so. O SHA-256 deve vir de uma fonte independente que você confira. O pacote é instalado em armazenamento privado e passa por validação estrutural. Isso ainda não comprova que o Minecraft possa iniciar.")
                .setView(form)
                .setPositiveButton("Instalar", (dialog, which) -> startRuntimeInstall(
                        urlField.getText().toString().trim(),
                        digestField.getText().toString().trim(),
                        idField.getText().toString().trim(),
                        majorField.getText().toString().trim(),
                        rootField.getText().toString().trim()))
                .setNegativeButton("Cancelar", null).create());
    }

    /** Installs one of the four checksum-pinned Mojo/Pojav Android ARM64 packages. */
    private void showOfficialRuntimeInstallDialog() {
        if (runtimeInstallInProgress || isFinishing() || isDestroyed()) return;
        if (runtimeManager == null) {
            try {
                runtimeManager = new RuntimeManager(this, new File(getFilesDir(), "runtimes"));
            } catch (IOException | RuntimeException error) {
                runtimeInstallMessage = "Não foi possível abrir o registro local: " + shortError(error);
                updateRuntimeControls();
                return;
            }
        }
        final int[] majors = {8, 17, 21, 25};
        String[] labels = {
                "Java 8 — compatibilidade com Minecraft antigo (ex.: 1.12.2)",
                "Java 17 — versões modernas",
                "Java 21 — versões modernas",
                "Java 25 — runtime mais recente disponível"
        };
        showStyledDialog(new AlertDialog.Builder(this)
                .setTitle("Instalar runtime oficial ARM64")
                .setItems(labels, (dialog, which) -> startOfficialRuntimeInstall(majors[which]))
                .setNegativeButton("Cancelar", null).create());
    }

    private void startOfficialRuntimeInstall(final int major) {
        if (runtimeInstallInProgress) return;
        if (major != 8 && major != 17 && major != 21 && major != 25) {
            toast("Versão Java não suportada.");
            return;
        }
        if (runtimeManager == null) {
            toast("Registro de runtimes indisponível. Atualize o diagnóstico.");
            return;
        }
        runtimeInstallInProgress = true;
        runtimeInstallMessage = "Preparando instalação oficial do Java " + major + "…";
        final int generation = ++runtimeInstallGeneration;
        updateRuntimeControls();
        try {
            runtimeInstallOperation = runtimeManager.installPinnedPojavAsync(major,
                    new br.com.nexuslauncher.game.runtime.PinnedPojavRuntimeInstaller.Listener() {
                        @Override public void onProgress(int version, String phase, long complete, long total) {
                            MAIN_EXECUTOR.execute(() -> {
                                if (generation != runtimeInstallGeneration || isFinishing() || isDestroyed()) return;
                                runtimeInstallMessage = "Java " + version + ": " + phase
                                        + (total > 0 ? " (" + formatBytes(complete) + " / " + formatBytes(total) + ")" : "");
                                updateRuntimeControls();
                            });
                        }
                    }, MAIN_EXECUTOR, new RuntimeManager.Callback<RuntimeRegistry.Entry>() {
                        @Override public void onComplete(RuntimeRegistry.Entry entry, Exception error) {
                            onRuntimeInstallComplete(generation,
                                    "nexus-pojav-java-" + major + "-arm64-v1", entry, error);
                        }
                    });
        } catch (RuntimeException error) {
            runtimeInstallInProgress = false;
            runtimeInstallOperation = null;
            runtimeInstallMessage = "Não foi possível iniciar a instalação oficial: " + shortError(error);
            updateRuntimeControls();
        }
    }

    private void startRuntimeInstall(String url, String digest, String id, String majorText, String root) {
        if (runtimeInstallInProgress) return;
        if (!url.startsWith("https://") || url.length() > 2048) {
            runtimeInstallMessage = "URL inválida: use HTTPS.";
            updateRuntimeControls();
            return;
        }
        if (!digest.matches("[0-9a-fA-F]{64}")) {
            runtimeInstallMessage = "SHA-256 inválido: informe 64 dígitos hexadecimais.";
            updateRuntimeControls();
            return;
        }
        if (!id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}")) {
            runtimeInstallMessage = "ID inválido: use letras, números, ponto, hífen ou sublinhado.";
            updateRuntimeControls();
            return;
        }
        int major;
        try {
            major = Integer.parseInt(majorText);
        } catch (NumberFormatException badMajor) {
            major = -1;
        }
        if (major != 8 && major != 17 && major != 21 && major != 25) {
            runtimeInstallMessage = "Versão Java inválida: use 8, 17, 21 ou 25.";
            updateRuntimeControls();
            return;
        }
        runtimeInstallInProgress = true;
        runtimeInstallMessage = "Baixando e verificando o runtime " + id + "…";
        final int generation = ++runtimeInstallGeneration;
        updateRuntimeControls();
        try {
            runtimeInstallOperation = runtimeManager.installAsync(url, id, major, digest, root,
                    MAIN_EXECUTOR,
                    new RuntimeManager.Callback<RuntimeRegistry.Entry>() {
                        @Override public void onComplete(RuntimeRegistry.Entry entry, Exception error) {
                            onRuntimeInstallComplete(generation, id, entry, error);
                        }
                    });
        } catch (RuntimeException rejected) {
            runtimeInstallInProgress = false;
            runtimeInstallOperation = null;
            runtimeInstallMessage = "A instalação não pôde ser iniciada: " + shortError(rejected);
            updateRuntimeControls();
        }
    }

    private void onRuntimeInstallComplete(int generation, String id,
            RuntimeRegistry.Entry entry, Exception error) {
        if (isFinishing() || isDestroyed() || generation != runtimeInstallGeneration) return;
        runtimeInstallOperation = null;
        runtimeInstallInProgress = false;
        if (error != null) {
            runtimeInstallMessage = "Instalação falhou: " + shortError(error);
        } else {
            runtimeInstallMessage = "Runtime " + id + " instalado e registrado nesta sessão; já pode ser selecionado pelo fluxo JOGAR e testado com java -version.";
            boolean present = false;
            for (RuntimeRegistry.Entry existing : runtimeEntries) {
                if (existing != null && id.equals(existing.id)) present = true;
            }
            if (!present && entry != null) runtimeEntries.add(entry);
        }
        updateRuntimeControls();
    }

    private void runJavaVersionCheck() {
        if (runtimeVersionCheckInProgress || isFinishing() || isDestroyed()) return;
        if (runtimeManager == null) {
            runtimeInstallMessage = "Atualize o diagnóstico antes de testar o runtime.";
            updateRuntimeControls();
            return;
        }
        RuntimeRegistry.Entry target = null;
        if (!"auto".equals(selectedRuntimeId)) {
            for (RuntimeRegistry.Entry entry : runtimeEntries) {
                if (entry != null && selectedRuntimeId.equals(entry.id)
                        && entry.validatedForUse && entry.deviceCompatible) {
                    target = entry;
                    break;
                }
            }
        } else {
            for (RuntimeRegistry.Entry entry : runtimeEntries) {
                if (entry != null && entry.validatedForUse && entry.deviceCompatible) {
                    target = entry;
                    break;
                }
            }
        }
        if (target == null) {
            runtimeInstallMessage = "Nenhum runtime verificado nesta sessão. Instale e registre um runtime primeiro.";
            updateRuntimeControls();
            return;
        }
        runtimeVersionCheckInProgress = true;
        final int generation = ++runtimeVersionGeneration;
        final RuntimeRegistry.Entry selected = target;
        updateRuntimeControls();
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            worker.execute(new Runnable() {
                @Override public void run() {
                    try {
                        JliJavaVersionCheck.run(LauncherActivity.this, runtimeManager.registry(),
                                selected, MAIN_EXECUTOR,
                                new JliJavaVersionCheck.Listener() {
                                    @Override public void onComplete(JavaVersionOutput result) {
                                        onJavaVersionComplete(generation, worker, result);
                                    }
                                });
                    } catch (IOException | RuntimeException failure) {
                        IOException error = failure instanceof IOException
                                ? (IOException) failure
                                : new IOException(String.valueOf(failure.getMessage()));
                        onJavaVersionComplete(generation, worker, JavaVersionOutput.parse(null, null, error));
                    }
                }
            });
        } catch (RuntimeException rejected) {
            worker.shutdownNow();
            runtimeVersionCheckInProgress = false;
            updateRuntimeControls();
        }
    }

    private void onJavaVersionComplete(int generation, ExecutorService worker, JavaVersionOutput result) {
        worker.shutdownNow();
        if (isFinishing() || isDestroyed() || generation != runtimeVersionGeneration) return;
        runtimeVersionCheckInProgress = false;
        updateRuntimeControls();
        StringBuilder message = new StringBuilder();
        if (result.dispatchError != null) {
            message.append("Despacho falhou: ").append(result.dispatchError.getMessage());
        } else if (result.jliExitCode != null) {
            message.append("Código do processo JLI: ").append(result.jliExitCode.intValue());
        } else {
            message.append("O despacho não retornou um resultado.");
        }
        if (result.runtimeVersion != null) {
            message.append("\nJava reportado: ").append(result.runtimeVersion);
        } else {
            message.append("\nVersão não identificada na saída capturada.");
        }
        if (!result.outputLines.isEmpty()) {
            message.append("\n\nSaída capturada:");
            for (String line : result.outputLines) message.append("\n| ").append(line);
        }
        showStyledDialog(new AlertDialog.Builder(this)
                .setTitle(result.runtimeVersion != null ? "java -version: runtime iniciou" : "java -version: sem versão identificada")
                .setMessage(message.toString())
                .setPositiveButton("Fechar", null).create());
    }

    private String runtimeDiagnostics() {
        if (!runtimeScanComplete) {
            return runtimeScanMessage + "\n\nJava 8, 17, 21 e 25: sem diagnóstico confirmado.\n"
                    + "Execução bloqueada: este app não inicia uma JVM Android nem possui integração JNI/processo.";
        }
        StringBuilder text = new StringBuilder(runtimeScanMessage);
        int[] majors = {8, 17, 21, 25};
        for (int major : majors) {
            List<RuntimeRegistry.Entry> matching = new ArrayList<>();
            for (RuntimeRegistry.Entry entry : runtimeEntries)
                if (entry != null && entry.javaMajor == major) matching.add(entry);
            text.append("\n\nJava ").append(major).append(": ");
            if (matching.isEmpty()) {
                text.append("não encontrado. Use “Instalar Java oficial” para baixar e verificar o pacote ARM64 desta versão.");
                continue;
            }
            int shown = Math.min(3, matching.size());
            for (int i = 0; i < shown; i++) {
                RuntimeRegistry.Entry entry = matching.get(i);
                text.append("\n• ").append(entry.id).append(" — ");
                if (entry.validatedForUse && entry.deviceCompatible) text.append("validado nesta sessão");
                else text.append("não autorizado para uso");
                if (!entry.deviceCompatible) text.append("; incompatível com API/ABI informada");
                if (!entry.problems.isEmpty()) {
                    text.append(". Motivo: ");
                    for (int p = 0; p < entry.problems.size(); p++) {
                        if (p > 0) text.append("; ");
                        text.append(entry.problems.get(p));
                    }
                }
            }
            if (matching.size() > shown) text.append("\n… e mais ").append(matching.size() - shown).append(" entrada(s).");
        }
        int unknown = 0;
        for (RuntimeRegistry.Entry entry : runtimeEntries)
            if (entry != null && entry.javaMajor != 8 && entry.javaMajor != 17 && entry.javaMajor != 21 && entry.javaMajor != 25) unknown++;
        if (unknown > 0) {
            text.append("\n\nEntradas inválidas ou de versão não suportada: ").append(unknown).append(".");
            int shown = 0;
            for (RuntimeRegistry.Entry entry : runtimeEntries) {
                if (entry == null || entry.javaMajor == 8 || entry.javaMajor == 17 || entry.javaMajor == 21 || entry.javaMajor == 25 || shown >= 3) continue;
                text.append("\n• ").append(entry.id).append(" — ");
                text.append(entry.problems.isEmpty() ? "versão Java não identificada ou não suportada" : entry.problems.get(0));
                shown++;
            }
        }
        text.append("\n\nJOGAR: o despacho experimental JLI está conectado; a descoberta nunca autoriza execução por si só e o resultado depende de um runtime verificado nesta sessão.");
        return text.toString();
    }

    private static final class RuntimeRefreshCallback implements RuntimeManager.Callback<List<RuntimeRegistry.Entry>> {
        private final WeakReference<LauncherActivity> activityRef;
        private final RuntimeManager manager;
        private final int generation;

        RuntimeRefreshCallback(LauncherActivity activity, RuntimeManager manager, int generation) {
            this.activityRef = new WeakReference<>(activity);
            this.manager = manager;
            this.generation = generation;
        }

        @Override public void onComplete(List<RuntimeRegistry.Entry> result, Exception error) {
            LauncherActivity activity = activityRef.get();
            if (activity != null) activity.onRuntimeRefreshComplete(manager, generation, result, error);
        }
    }

    private void refreshCatalog() {
        if (loadingVersions || worker == null || worker.isShutdown()) return;
        loadingVersions = true;
        catalogMessage = "Carregando versões…";
        updateVisibleStatus();
        worker.execute(() -> {
            try {
                List<VersionEntry> result = CatalogClient.versions();
                List<VersionEntry> safe = result == null ? Collections.emptyList() : new ArrayList<>(result);
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    versions = safe;
                    loadingVersions = false;
                    if (!containsGameVersion(versions, selectedGameVersion)) {
                        selectedGameVersion = firstGameVersion(versions);
                        selectedLoaderVersion = "";
                        loaderVersions.clear();
                    }
                    catalogMessage = versions.isEmpty() ? "Catálogo respondeu sem versões." : "" + versions.size() + " versões carregadas.";
                    savePreferences();
                    refreshOpenVersionPicker();
                    updateVisibleStatus();
                    refreshLoaderVersions();
                });
            } catch (IOException | RuntimeException e) {
                postCatalogError(e);
            }
        });
    }

    private void refreshLoaderVersions() {
        if (selectedGameVersion.isEmpty()) {
            loadingLoaderVersions = false;
            loaderVersions.clear();
            loaderCatalogMessage = "Selecione uma versão do Minecraft primeiro.";
            updateVisibleStatus();
            return;
        }
        String compatibility = CatalogClient.compatibilityMessage(selectedGameVersion, selectedLoader);
        if (compatibility != null) {
            loadingLoaderVersions = false;
            loaderVersions.clear();
            selectedLoaderVersion = "";
            loaderCatalogMessage = compatibility;
            savePreferences();
            updateVisibleStatus();
            return;
        }
        if (loadingLoaderVersions || worker == null || worker.isShutdown()) {
            updateVisibleStatus();
            return;
        }
        loadingLoaderVersions = true;
        loaderCatalogMessage = "Consultando catálogo…";
        updateVisibleStatus();
        final String game = selectedGameVersion;
        final String loader = selectedLoader;
        worker.execute(() -> {
            try {
                List<LoaderEntry> result = CatalogClient.loaders(game, loader);
                List<LoaderEntry> safe = result == null ? Collections.emptyList() : new ArrayList<>(result);
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    loadingLoaderVersions = false;
                    if (!game.equals(selectedGameVersion) || !loader.equals(selectedLoader)) {
                        refreshLoaderVersions();
                        return;
                    }
                    loaderVersions = safe;
                    if (safe.isEmpty()) {
                        selectedLoaderVersion = "";
                        loaderCatalogMessage = "Nenhuma versão de loader disponível no catálogo.";
                    } else {
                        // Preserve a saved choice if it is still present in the fetched catalog.
                        if (!containsLoaderVersion(safe, selectedLoaderVersion))
                            selectedLoaderVersion = safeText(safe.get(0).version);
                        loaderCatalogMessage = safe.size() + " versões encontradas.";
                    }
                    savePreferences();
                    updateVisibleStatus();
                    if (loaderVersionPickerPending) {
                        loaderVersionPickerPending = false;
                        if (!safe.isEmpty()) chooseLoaderVersion();
                    }
                });
            } catch (IOException | RuntimeException e) {
                postLoaderError(e, game, loader);
            }
        });
    }

    private boolean containsGameVersion(List<VersionEntry> entries, String value) {
        if (value == null || value.isEmpty()) return false;
        for (VersionEntry entry : entries)
            if (entry != null && safeText(entry.id).equals(value)) return true;
        return false;
    }

    private String firstGameVersion(List<VersionEntry> entries) {
        for (VersionEntry entry : entries) {
            String id = entry == null ? "" : safeText(entry.id);
            if (!id.isEmpty()) return id;
        }
        return "";
    }

    private boolean containsLoaderVersion(List<LoaderEntry> entries, String value) {
        for (LoaderEntry entry : entries)
            if (entry != null && safeText(entry.version).equals(value)) return true;
        return false;
    }

    private void postLoaderError(Exception e, String requestedGame, String requestedLoader) {
        main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            loadingLoaderVersions = false;
            // A request for an old selection must not hide the new selection's fetch.
            if (!requestedGame.equals(selectedGameVersion) || !requestedLoader.equals(selectedLoader)) {
                refreshLoaderVersions();
                return;
            }
            String detail = e.getMessage();
            if (detail == null || detail.trim().isEmpty()) detail = e.getClass().getSimpleName();
            loaderCatalogMessage = "Não foi possível carregar versões do loader: " + detail;
            loaderVersionPickerPending = false;
            updateVisibleStatus();
        });
    }

    private void postCatalogError(Exception e) {
        main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            loadingVersions = false;
            String detail = e.getMessage();
            if (detail == null || detail.trim().isEmpty()) detail = e.getClass().getSimpleName();
            catalogMessage = "Não foi possível carregar o catálogo: " + detail;
            updateVisibleStatus();
        });
    }

    private void updateVisibleStatus() {
        if (page == 1 || page == 2 || page == 0) {
            final int visiblePage = page;
            int oldScroll = 0;
            if (content != null && content.getChildCount() > 0
                    && content.getChildAt(0) instanceof ScrollView) {
                oldScroll = ((ScrollView) content.getChildAt(0)).getScrollY();
            }
            final int savedScroll = oldScroll;
            showPage(visiblePage, false);
            final int expectedGeneration = renderGeneration;
            if (savedScroll > 0) {
                content.post(() -> {
                    if (page == visiblePage && renderGeneration == expectedGeneration
                            && content.getChildCount() > 0
                            && content.getChildAt(0) instanceof ScrollView) {
                        ((ScrollView) content.getChildAt(0)).scrollTo(0, savedScroll);
                    }
                });
            }
        }
    }

    private String loaderMessage() {
        if (selectedGameVersion == null || selectedGameVersion.isEmpty()) return "Selecione uma versão do Minecraft primeiro.";
        return loaderCatalogMessage;
    }

    private void chooseGameVersion() {
        if (loaderDownloadInProgress) { toast("Aguarde o download do loader terminar."); return; }

        final List<VersionEntry> visibleVersions = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        LinearLayout picker = new LinearLayout(this);
        picker.setOrientation(LinearLayout.VERTICAL);
        picker.setPadding(dp(14), dp(2), dp(14), 0);

        EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("Buscar ID, tipo ou data");
        styleInput(search);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        search.setText(versionSearchQuery);
        search.setSelection(search.length());
        picker.addView(search, margin(matchWrap(), 0, 0, 0, 5));

        final Runnable[] refreshHolder = new Runnable[1];
        final NexusActionButton[] categoryButtons = new NexusActionButton[VERSION_FILTER_LABELS.length];
        for (int rowIndex = 0; rowIndex < 2; rowIndex++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int column = 0; column < 3; column++) {
                final int categoryIndex = rowIndex * 3 + column;
                NexusActionButton button = quietButton(VERSION_FILTER_LABELS[categoryIndex]);
                button.setTextSize(10);
                button.setMinHeight(dp(42));
                button.setPadding(dp(2), 0, dp(2), 0);
                button.setSingleLine(true);
                button.setOnClickListener(v -> {
                    versionFilterCategory = VERSION_FILTER_CATEGORIES[categoryIndex];
                    if (refreshHolder[0] != null) refreshHolder[0].run();
                });
                categoryButtons[categoryIndex] = button;
                row.addView(button, margin(new LinearLayout.LayoutParams(0, dp(42), 1f), 2, 2, 2, 2));
            }
            picker.addView(row, matchWrap());
        }

        TextView selectionStatus = text("", 10, MUTED, false);
        selectionStatus.setMaxLines(2);
        picker.addView(selectionStatus, margin(matchWrap(), 0, 4, 0, 3));

        TextView empty = text("Nenhuma versão corresponde aos filtros", 12, MUTED, false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(8), dp(12), dp(8), dp(12));
        picker.addView(empty, matchWrap());
        ListView list = new ListView(this);
        list.setBackgroundColor(CARD);
        list.setDivider(round(Color.rgb(47, 53, 62), 1));
        list.setDividerHeight(dp(1));
        list.setCacheColorHint(CARD);
        list.setEmptyView(empty);
        picker.addView(list, new LinearLayout.LayoutParams(-1, dp(235)));

        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView item = convertView instanceof TextView
                        ? (TextView) convertView : text("", 13, WHITE, false);
                item.setText(getItem(position));
                item.setTextColor(WHITE);
                item.setMinHeight(dp(48));
                item.setPadding(dp(12), dp(7), dp(12), dp(7));
                item.setBackground(round(Color.rgb(31, 35, 43), 10));
                return item;
            }
        };
        list.setAdapter(adapter);

        final AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Escolher versão")
                .setView(picker).setNegativeButton("Cancelar", null).create();
        final Runnable refresh = () -> {
            visibleVersions.clear();
            visibleVersions.addAll(VersionCatalogFilter.filter(
                    versions, versionFilterCategory, versionSearchQuery));
            labels.clear();
            for (VersionEntry version : visibleVersions) {
                String type = safeText(version.type);
                labels.add(version.id + (type.isEmpty() ? "" : "  ·  " + type));
            }
            adapter.notifyDataSetChanged();
            updateVersionFilterButtons(categoryButtons);

            if (safeText(selectedGameVersion).isEmpty()) {
                selectionStatus.setText("Seleção atual: nenhuma");
            } else if (VersionCatalogFilter.findById(versions, selectedGameVersion) == null) {
                selectionStatus.setText("Seleção salva: " + selectedGameVersion
                        + " (não encontrada no catálogo atual)");
            } else {
                boolean isVisible = false;
                for (VersionEntry version : visibleVersions) {
                    if (selectedGameVersion.equals(version.id)) { isVisible = true; break; }
                }
                selectionStatus.setText("Seleção atual: " + selectedGameVersion
                        + (isVisible ? "" : " (oculta pelos filtros)"));
            }
        };
        refreshHolder[0] = refresh;
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                versionSearchQuery = s == null ? "" : s.toString();
                refresh.run();
            }
            @Override public void afterTextChanged(Editable editable) { }
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= visibleVersions.size()) return;
            VersionEntry chosen = visibleVersions.get(position);
            selectedGameVersion = chosen.id;
            selectedLoaderVersion = "";
            loaderVersions.clear();
            loaderCatalogMessage = "Consultando catálogo…";
            savePreferences();
            dialog.dismiss();
            refreshLoaderVersions();
            showPage(page, false);
        });
        versionPickerRefresh = refresh;
        dialog.setOnDismissListener(ignored -> {
            if (versionPickerRefresh == refresh) versionPickerRefresh = null;
        });
        refresh.run();
        showStyledDialog(dialog);
    }

    private void updateVersionFilterButtons(NexusActionButton[] buttons) {
        for (int i = 0; i < buttons.length; i++) {
            boolean selected = VERSION_FILTER_CATEGORIES[i] == versionFilterCategory;
            buttons[i].setBackground(buttonBackground(selected ? ACCENT : Color.rgb(43, 47, 55)));
            buttons[i].setTextColor(selected ? INK : WHITE);
            buttons[i].setSelected(selected);
            buttons[i].setContentDescription(VERSION_FILTER_LABELS[i] + (selected ? ", selecionado" : ""));
        }
    }

    private void refreshOpenVersionPicker() {
        if (versionPickerRefresh != null) versionPickerRefresh.run();
    }

    private void chooseLoaderVersion() {
        if (loaderDownloadInProgress) { toast("Aguarde o download atual terminar."); return; }
        if (loaderVersions.isEmpty()) {
            toast("Nenhuma versão de loader carregada para a seleção atual.");
            return;
        }
        List<LoaderEntry> valid = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (LoaderEntry entry : loaderVersions) {
            if (entry == null || safeText(entry.version).isEmpty()) continue;
            valid.add(entry);
            labels.add(entry.version);
        }
        if (labels.isEmpty()) { toast("O catálogo não trouxe versões válidas."); return; }
        showStyledDialog(new AlertDialog.Builder(this).setTitle("Escolher " + selectedLoader)
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    selectedLoaderVersion = safeText(valid.get(which).version);
                    savePreferences();
                    showPage(page, false);
                }).setNegativeButton("Cancelar", null).create());
    }

    private void confirmLoaderDownload() {
        if ("optifine".equals(selectedLoader)) {
            toast("O catálogo OptiFine está disponível, mas a instalação do cliente patchado ainda não foi implementada.");
            return;
        }
        if (loaderDownloadInProgress) { toast("Já existe um download de loader em andamento."); return; }
        final String game = safeText(selectedGameVersion);
        final String loader = normalizeLoader(selectedLoader);
        final String version = safeText(selectedLoaderVersion);
        if (game.isEmpty() || version.isEmpty() || loadingLoaderVersions) {
            toast("Selecione uma versão do Minecraft e do loader já carregadas.");
            return;
        }
        final String label = selectedLoaderLabelFor(loader);
        final String operation;
        if ("fabric".equals(loader) || "quilt".equals(loader))
            operation = "Baixará e validará os metadados/perfil e as bibliotecas de " + label + ". Não instala nem habilita o loader.";
        else
            operation = "Baixará somente o instalador de " + label + ". O instalador NÃO será executado e o loader não será instalado.";
        showStyledDialog(new AlertDialog.Builder(this).setTitle("Baixar " + label + " " + version + "?")
                .setMessage("Minecraft " + game + ". " + operation
                        + " O download pode consumir dados móveis e armazenamento. Nenhum loader ficará funcional até uma integração posterior. Deseja continuar?")
                .setNegativeButton("Agora não", null)
                .setPositiveButton("Confirmar download", (dialog, which) -> startLoaderDownload(game, loader, version))
                .create());
    }

    private String selectedLoaderLabelFor(String loader) {
        for (int i = 0; i < LOADER_IDS.length; i++) if (LOADER_IDS[i].equals(loader)) return LOADER_LABELS[i];
        return "loader";
    }

    private void startLoaderDownload(final String game, final String loader, final String version) {
        if (!game.equals(safeText(selectedGameVersion)) || !loader.equals(normalizeLoader(selectedLoader))
                || !version.equals(safeText(selectedLoaderVersion))) {
            toast("A seleção mudou; confira o loader e tente novamente.");
            return;
        }
        final Object token = new Object();
        synchronized (INSTALL_LOCK) {
            if (activeVanillaInstallToken != null || activeLoaderDownloadToken != null) {
                toast("Outro download/preparo está usando os arquivos do jogo. Aguarde terminar.");
                return;
            }
            activeLoaderDownloadToken = token;
            loaderDownloadInProgress = true;
            loaderDownloadMessage = "Iniciando download de " + selectedLoaderLabelFor(loader) + " " + version + "…";
        }
        observedLoaderDownloadToken = token;
        updateLoaderControls();
        main.removeCallbacks(loaderDownloadPoll);
        main.postDelayed(loaderDownloadPoll, 250L);
        final File gameDir = new File(getFilesDir(), "minecraft");
        final String loaderLabel = selectedLoaderLabelFor(loader);
        try {
            LOADER_DOWNLOAD_EXECUTOR.execute(() -> {
                try {
                    if (!gameDir.isDirectory() && !gameDir.mkdirs() && !gameDir.isDirectory())
                        throw new IOException("Não foi possível criar o diretório de arquivos do Minecraft.");
                    if ("fabric".equals(loader) || "quilt".equals(loader)) {
                        updateLoaderDownloadStatus(token, "Obtendo e validando o perfil oficial de "
                                + loaderLabel + " para Minecraft " + game + "…");
                        ModLoaderPreparer.Loader family = "fabric".equals(loader)
                                ? ModLoaderPreparer.Loader.FABRIC : ModLoaderPreparer.Loader.QUILT;
                        ModLoaderPreparer.PreparedProfile profile = ModLoaderPreparer.prepare(family, game, version, gameDir);
                        updateLoaderDownloadStatus(token, "Perfil validado; baixando " + profile.artifactCount()
                                + " bibliotecas. A API não fornece porcentagem detalhada…");
                        ModLoaderPreparer.ArtifactResult result = ModLoaderPreparer.downloadArtifacts(profile, gameDir);
                        updateLoaderDownloadStatus(token, loaderLabel + " " + version
                                + " preparado: " + result.files.size() + " bibliotecas, " + formatBytes(result.bytes)
                                + "; " + result.checksumVerifiedCount + " checksums verificados. Não instalado nem executável.");
                    } else {
                        updateLoaderDownloadStatus(token, "Baixando instalador de " + loaderLabel
                                + " " + version + "… Sem porcentagem detalhada disponível; ele não será executado.");
                        ModLoaderInstallerDownloader.download(game, loader, version, gameDir);
                        updateLoaderDownloadStatus(token, "Instalador de " + loaderLabel + " " + version
                                + " baixado. NÃO foi executado; o loader não foi instalado e não funciona no jogo.");
                    }
                } catch (Exception error) {
                    finishLoaderDownload(token, "Falha ao baixar/preparar " + loaderLabel
                            + ": " + shortError(error) + ". Nada foi executado.");
                    return;
                }
                finishLoaderDownload(token, loaderDownloadMessage);
            });
        } catch (RuntimeException error) {
            finishLoaderDownload(token, "Não foi possível iniciar o download: " + shortError(error));
        }
    }

    private static void updateLoaderDownloadStatus(Object token, String message) {
        synchronized (INSTALL_LOCK) {
            if (activeLoaderDownloadToken == token) loaderDownloadMessage = message;
        }
    }

    private static void finishLoaderDownload(Object token, String message) {
        synchronized (INSTALL_LOCK) {
            if (activeLoaderDownloadToken != token) return;
            loaderDownloadMessage = message;
            loaderDownloadInProgress = false;
            activeLoaderDownloadToken = null;
        }
    }

    private void updateLoaderControls() {
        boolean busy = loaderDownloadInProgress;
        if (loaderDownloadStatusView != null) loaderDownloadStatusView.setText(loaderDownloadMessage);
        if (downloadLoaderButton != null) {
            boolean selectionReady = !safeText(selectedGameVersion).isEmpty()
                    && !safeText(selectedLoaderVersion).isEmpty() && !loadingLoaderVersions
                    && CatalogClient.compatibilityMessage(selectedGameVersion, selectedLoader) == null;
            boolean optifineCatalogOnly = "optifine".equals(selectedLoader);
            downloadLoaderButton.setEnabled(!busy && selectionReady && !optifineCatalogOnly);
            downloadLoaderButton.setText(optifineCatalogOnly
                    ? "Instalação do OptiFine em integração"
                    : busy ? "Download em andamento…" : "Baixar loader selecionado");
            downloadLoaderButton.setAlpha(downloadLoaderButton.isEnabled() ? 1f : 0.55f);
        }
    }

    private void adoptActiveVanillaInstall() {
        synchronized (INSTALL_LOCK) {
            if (activeVanillaInstallToken == null) return;
            observedInstallToken = activeVanillaInstallToken;
            installTask = activeVanillaInstallTask;
            installInProgress = true;
            installMessage = "Uma preparação já está em andamento; aguardando o progresso…";
        }
        main.postDelayed(globalInstallPoll, 500L);
    }

    private static void releaseGlobalInstall(Object token) {
        synchronized (INSTALL_LOCK) {
            if (activeVanillaInstallToken == token) {
                activeVanillaInstallToken = null;
                activeVanillaInstallTask = null;
            }
        }
    }

    private boolean isSelectedReleaseSupported() {
        if (selectedGameVersion == null || selectedGameVersion.isEmpty()) return false;
        for (VersionEntry entry : versions) {
            if (entry != null && selectedGameVersion.equals(safeText(entry.id)))
                return "release".equalsIgnoreCase(safeText(entry.type));
        }
        return false;
    }

    private void confirmPrepareVanilla() {
        if (installInProgress) {
            toast("Já existe uma preparação em andamento.");
            return;
        }
        if (!isSelectedReleaseSupported()) {
            toast("Selecione uma versão estável (release) carregada no catálogo.");
            return;
        }
        final String versionId = selectedGameVersion;
        showStyledDialog(new AlertDialog.Builder(this).setTitle("Preparar Minecraft " + versionId + "?")
                .setMessage("Isso inicia agora o download de arquivos oficiais do Minecraft Java. O tamanho pode chegar a vários GB e consumir dados móveis e armazenamento. Esta etapa não baixa runtime Java ARM64, não configura renderizador/ponte Android, não instala loaders e não permite jogar. Continuar?")
                .setNegativeButton("Agora não", null)
                .setPositiveButton("Continuar e baixar", (dialog, which) -> startVanillaInstall(versionId))
                .create());
    }

    private void startVanillaInstall(String versionId) {
        if (installInProgress || !versionId.equals(selectedGameVersion) || !isSelectedReleaseSupported()) {
            toast("A seleção mudou ou não é compatível. Confira a versão novamente.");
            return;
        }
        final Object globalToken = new Object();
        synchronized (INSTALL_LOCK) {
            if (activeLoaderDownloadToken != null) {
                installMessage = "Um download de loader está usando os arquivos do jogo; aguarde antes de preparar a versão.";
                updateInstallControls();
                return;
            }
            if (activeVanillaInstallToken != null) {
                installInProgress = true;
                observedInstallToken = activeVanillaInstallToken;
                installTask = activeVanillaInstallTask;
                installMessage = "Outra preparação ainda está encerrando; aguarde antes de iniciar outra.";
                updateInstallControls();
                main.postDelayed(globalInstallPoll, 500L);
                return;
            }
            activeVanillaInstallToken = globalToken;
            activeVanillaInstallTask = null;
        }
        installInProgress = true;
        installMessage = "Iniciando preparação de " + versionId + "…";
        final int generation = ++installGeneration;
        updateInstallControls();
        final VanillaInstaller installer;
        try {
            installer = new VanillaInstaller(new File(getFilesDir(), "minecraft"));
        } catch (IOException | RuntimeException error) {
            releaseGlobalInstall(globalToken);
            installInProgress = false;
            installMessage = "Não foi possível preparar o diretório privado: " + shortError(error);
            updateInstallControls();
            return;
        }

        try {
            VanillaInstaller.InstallTask task = installer.installAsync(versionId,
                    new VanillaInstallListener(this, main, generation, globalToken));
            installTask = task;
            synchronized (INSTALL_LOCK) {
                if (activeVanillaInstallToken == globalToken) activeVanillaInstallTask = task;
            }
        } catch (RuntimeException error) {
            releaseGlobalInstall(globalToken);
            installTask = null;
            installInProgress = false;
            installMessage = "Não foi possível iniciar o download: " + shortError(error);
            updateInstallControls();
        }
    }

    /** Static listener plus a weak Activity reference prevents the worker retaining a destroyed screen. */
    private static final class VanillaInstallListener implements VanillaInstaller.Listener {
        private final WeakReference<LauncherActivity> activityRef;
        private final Handler handler;
        private final int generation;
        private final Object globalToken;
        private final AtomicLong lastProgressAt = new AtomicLong(0L);

        VanillaInstallListener(LauncherActivity activity, Handler handler, int generation, Object token) {
            this.activityRef = new WeakReference<>(activity);
            this.handler = handler;
            this.generation = generation;
            this.globalToken = token;
        }

        @Override public void onProgress(VanillaInstaller.Progress progress) {
            long now = SystemClock.uptimeMillis();
            long previous = lastProgressAt.get();
            if (now - previous < 250L && progress.stage != VanillaInstaller.Stage.COMPLETE) return;
            if (!lastProgressAt.compareAndSet(previous, now)) return;
            final String message = progressMessage(progress);
            handler.post(() -> {
                LauncherActivity activity = activityRef.get();
                if (activity != null) activity.onVanillaProgress(generation, message);
            });
        }

        @Override public void onSuccess(VanillaInstaller.InstallResult result) {
            releaseGlobalInstall(globalToken);
            handler.post(() -> {
                LauncherActivity activity = activityRef.get();
                if (activity != null) activity.onVanillaSuccess(generation, result);
            });
        }

        @Override public void onFailure(IOException error, boolean cancelled) {
            releaseGlobalInstall(globalToken);
            final String detail = cancelled ? "Cancelamento concluído." : "Falha: " + shortError(error);
            handler.post(() -> {
                LauncherActivity activity = activityRef.get();
                if (activity != null) activity.onVanillaFailure(generation, detail);
            });
        }
    }

    private static String progressMessage(VanillaInstaller.Progress progress) {
        String stage;
        switch (progress.stage) {
            case MANIFEST: stage = "Consultando manifesto oficial"; break;
            case VERSION_JSON: stage = "Baixando metadados"; break;
            case CLIENT: stage = "Baixando cliente"; break;
            case LIBRARIES: stage = "Baixando bibliotecas"; break;
            case ASSET_INDEX: stage = "Baixando índice de recursos"; break;
            case ASSETS: stage = "Baixando recursos"; break;
            default: stage = "Finalizando"; break;
        }
        if (progress.total > 0 && (progress.stage == VanillaInstaller.Stage.CLIENT
                || progress.stage == VanillaInstaller.Stage.ASSET_INDEX))
            return stage + " · " + formatBytes(progress.completed) + " / " + formatBytes(progress.total);
        if (progress.total >= 0 && (progress.stage == VanillaInstaller.Stage.LIBRARIES
                || progress.stage == VanillaInstaller.Stage.ASSETS))
            return stage + " · " + progress.completed + " / " + progress.total;
        return stage + "…";
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(java.util.Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        if (bytes < 1024L * 1024L * 1024L) return String.format(java.util.Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0));
        return String.format(java.util.Locale.ROOT, "%.2f GiB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private void onVanillaProgress(int generation, String message) {
        if (!isCurrentInstall(generation)) return;
        installMessage = message;
        updateInstallControls();
    }

    private void onVanillaSuccess(int generation, VanillaInstaller.InstallResult result) {
        if (!isCurrentInstall(generation)) return;
        installTask = null;
        installInProgress = false;
        installMessage = "Arquivos de " + result.versionId + " preparados (" + result.libraryPaths.size()
                + " bibliotecas, " + result.assetObjectCount + " recursos). Para executar: instale um runtime Java ARM64 verificado e use o fluxo experimental JOGAR (renderização/entrada ainda não integradas).";
        if (!result.unsupportedNativeLibraries.isEmpty())
            installMessage += " Bibliotecas nativas desktop foram omitidas.";
        updateInstallControls();
    }

    private void onVanillaFailure(int generation, String message) {
        if (!isCurrentInstall(generation)) return;
        installTask = null;
        installInProgress = false;
        installMessage = message;
        updateInstallControls();
    }

    private boolean isCurrentInstall(int generation) {
        return generation == installGeneration && !isFinishing() && !isDestroyed();
    }

    private void cancelVanillaInstall() {
        if (!installInProgress || installTask == null) return;
        installMessage = "Cancelamento solicitado; aguardando a interrupção segura…";
        installTask.cancel();
        updateInstallControls();
    }

    private void updateInstallControls() {
        if (installStatusView != null) installStatusView.setText(installMessage);
        if (prepareVersionButton != null) {
            prepareVersionButton.setEnabled(!installInProgress && isSelectedReleaseSupported());
            prepareVersionButton.setAlpha(prepareVersionButton.isEnabled() ? 1f : 0.55f);
        }
        if (cancelInstallButton != null)
            cancelInstallButton.setVisibility(installInProgress ? View.VISIBLE : View.GONE);
    }

    private static String shortError(Exception error) {
        String detail = error == null ? null : error.getMessage();
        if (detail == null || detail.trim().isEmpty()) detail = error == null ? "erro desconhecido" : error.getClass().getSimpleName();
        detail = detail.replace('\n', ' ').replace('\r', ' ').trim();
        return detail.length() > 180 ? detail.substring(0, 177) + "…" : detail;
    }

    private void confirmVanillaLaunch() {
        if (launchInProgress) {
            Toast.makeText(this, "Uma inicialização já está em andamento.", Toast.LENGTH_LONG).show();
            return;
        }
        if (offlineAccounts.getSelectedProfile() == null) {
            showStyledDialog(new AlertDialog.Builder(this).setTitle("Perfil necessário")
                    .setMessage("Crie e selecione um perfil offline na aba Contas antes de jogar.")
                    .setPositiveButton("Entendi", null).create());
            return;
        }
        if (selectedGameVersion == null || selectedGameVersion.isEmpty()) {
            showStyledDialog(new AlertDialog.Builder(this).setTitle("Versão necessária")
                    .setMessage("Selecione uma versão do Minecraft na aba Versões e prepare os arquivos dela primeiro.")
                    .setPositiveButton("Entendi", null).create());
            return;
        }
        if (!runtimeScanComplete) {
            // The registry is session-scoped: never dispatch against an unscanned registry.
            if (!runtimeScanInProgress) refreshRuntimeDiagnostics();
            Toast.makeText(this, "Verificando os runtimes instalados… aguarde terminar e toque em JOGAR novamente.", Toast.LENGTH_LONG).show();
            return;
        }
        LinearLayout consent = new LinearLayout(this);
        consent.setOrientation(LinearLayout.VERTICAL);
        consent.setPadding(dp(20), dp(8), dp(20), dp(4));
        TextView explanation = text(
                "O Nexus vai validar o pacote Java ARM64 fixado no aplicativo, preparar GLFW/GL4ES e chamar JLI em um processo separado. A inicialização ainda é experimental e pode falhar neste aparelho.",
                13, MUTED, false);
        consent.addView(explanation, matchWrap());

        CheckBox riskConsent = new CheckBox(this);
        riskConsent.setText("Entendo que o processo isolado do jogo pode encerrar inesperadamente; a interface do launcher permanece separada.");
        riskConsent.setTextColor(WHITE);
        riskConsent.setTextSize(13);
        consent.addView(riskConsent, margin(matchWrap(), 0, 12, 0, 0));

        CheckBox trustConsent = new CheckBox(this);
        trustConsent.setText("Confio no runtime ARM64 Pojav/Mojo cujo SHA-256 está fixado no Nexus e cuja instalação é autenticada pelo Android Keystore.");
        trustConsent.setTextColor(WHITE);
        trustConsent.setTextSize(13);
        consent.addView(trustConsent, margin(matchWrap(), 0, 8, 0, 0));

        AlertDialog consentDialog = new AlertDialog.Builder(this)
                .setTitle("Confirmar inicialização experimental")
                .setView(consent)
                .setPositiveButton("Iniciar", null)
                .setNegativeButton("Cancelar", null)
                .create();
        consentDialog.setOnShowListener(ignored -> {
            styleDialog(consentDialog);
            android.widget.Button start = consentDialog.getButton(AlertDialog.BUTTON_POSITIVE);
            start.setEnabled(false);
            CompoundButton.OnCheckedChangeListener gate = (button, checked) ->
                    start.setEnabled(riskConsent.isChecked() && trustConsent.isChecked());
            riskConsent.setOnCheckedChangeListener(gate);
            trustConsent.setOnCheckedChangeListener(gate);
            start.setOnClickListener(view -> {
                if (!riskConsent.isChecked() || !trustConsent.isChecked()) return;
                consentDialog.dismiss();
                startVanillaLaunch(true, true);
            });
        });
        consentDialog.show();
    }

    private void startVanillaLaunch(boolean riskAcknowledged, boolean trustMaterialAcknowledged) {
        if (launchInProgress) return;
        if (runtimeManager == null) {
            showStyledDialog(new AlertDialog.Builder(this)
                    .setTitle("Runtime ainda não preparado")
                    .setMessage("Atualize o diagnóstico e conclua a instalação verificada do Java 8 ARM64 antes de iniciar o Minecraft 1.12.2.")
                    .setPositiveButton("Entendi", null).create());
            return;
        }
        if ("ltw".equals(selectedRendererId)) {
            showStyledDialog(new AlertDialog.Builder(this)
                    .setTitle("Renderizador não aplicável")
                    .setMessage("LTW requer a pilha LWJGL3 e não se aplica ao pipeline"
                            + " LWJGL2 atual (Minecraft 1.12.2). Selecione Automático,"
                            + " Holy GL4ES, MobileGlues ou Zink.")
                    .setPositiveButton("Entendi", null).create());
            return;
        }

        launchInProgress = true;
        launchFlowStarted = false;
        gameLaunchHandle = null;
        launchWorker = Executors.newSingleThreadExecutor();
        final ExecutorService worker = launchWorker;
        final java.util.concurrent.atomic.AtomicReference<LaunchFlowController.Handle> handleRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        launchDialog = new AlertDialog.Builder(this)
                .setTitle("Preparando janela do Minecraft")
                .setMessage("Aguardando a superfície Android para o GLFW…")
                .setCancelable(false)
                .setNegativeButton("Cancelar", (dialog, which) -> {
                    LaunchFlowController.Handle handle = handleRef.get();
                    if (handle != null) handle.cancel();
                    JliRuntimeTerminator.terminate(this);
                    resetLaunchUi();
                    restoreGameSurfaceView();
                })
                .create();
        launchDialog.show();

        gameSurfaceView = new GlfwGameSurfaceView(this, new GlfwGameSurfaceView.Listener() {
            @Override public void onSurfaceAvailable(android.view.Surface surface, int width, int height) {
                startVanillaLaunchAfterSurface(surface, width, height, worker, handleRef,
                        riskAcknowledged, trustMaterialAcknowledged);
            }

            @Override public void onSurfaceSizeChanged(android.view.Surface surface, int width, int height) {
                AndroidJliLaunchService.InputSender sender = gameInputSender;
                if (sender != null) sender.updateSurface(width, height);
            }

            @Override public void onSurfaceDestroyed() {
                if (restoringGameSurface || !launchInProgress) return;
                LaunchFlowController.Handle handle = handleRef.get();
                if (handle != null) handle.cancel();
                JliRuntimeTerminator.terminate(LauncherActivity.this);
                resetLaunchUi();
                restoreGameSurfaceView();
                toast("A janela Android do jogo foi fechada.");
            }
        });
        gameSessionOverlay = new GameSessionOverlay(this, gameSurfaceView,
                new GameSessionOverlay.Listener() {
                    @Override public void onForceClose() {
                        LaunchFlowController.Handle active = gameLaunchHandle;
                        if (active != null) {
                            active.cancel();
                            JliRuntimeTerminator.terminate(LauncherActivity.this);
                            toast("Encerramento forçado solicitado.");
                            return;
                        }
                        boolean requested = JliRuntimeTerminator.terminate(LauncherActivity.this);
                        if (requested) {
                            toast("Encerramento forçado solicitado.");
                        } else {
                            GameSessionOverlay overlay = gameSessionOverlay;
                            if (overlay != null) overlay.setForceCloseAvailable(true);
                            toast("A inicialização ainda está preparando o processo. Tente novamente.");
                        }
                    }

                    @Override public void onResolutionChanged(int percent) {
                        GlfwGameSurfaceView active = gameSurfaceView;
                        if (active != null) active.setResolutionPercent(percent);
                    }

                    @Override public void onSendKey(int androidKeyCode, int unicodeChar, int metaState) {
                        AndroidJliLaunchService.InputSender sender = gameInputSender;
                        if (sender == null) {
                            toast("A entrada do jogo ainda não está pronta.");
                            return;
                        }
                        sender.sendKey(androidKeyCode, unicodeChar, metaState);
                    }
                });
        setContentView(gameSessionOverlay);
    }

    private void startVanillaLaunchAfterSurface(android.view.Surface surface, int surfaceWidth,
            int surfaceHeight, ExecutorService worker,
            java.util.concurrent.atomic.AtomicReference<LaunchFlowController.Handle> handleRef,
            boolean riskAcknowledged, boolean trustMaterialAcknowledged) {
        if (!launchInProgress || launchFlowStarted || surface == null || !surface.isValid()) return;
        launchFlowStarted = true;
        if (launchDialog != null) { launchDialog.dismiss(); launchDialog = null; }

        Handler mainHandler = new Handler(Looper.getMainLooper());
        Executor mainExecutor = mainHandler::post;
        try {
            LaunchFlowController.Inputs inputs = new LaunchFlowController.Inputs(
                    selectedGameVersion,
                    new File(getFilesDir(), "minecraft"),
                    runtimeManager.registry(),
                    new LaunchFlowController.RuntimeSelectionSource() {
                        @Override public RuntimeRegistry.Entry select(int requiredJavaMajor) throws IOException {
                            return selectRuntimeForLaunch(requiredJavaMajor);
                        }
                    },
                    offlineAccounts.getSelectedProfile().name,
                    null,
                    riskAcknowledged,
                    trustMaterialAcknowledged,
                    1024, surfaceWidth, surfaceHeight, surface, surfaceWidth, surfaceHeight,
                    selectedRendererId);
            LaunchFlowController.Handle createdHandle = LaunchFlowController.launch(
                    this, inputs, worker, mainExecutor, new LaunchFlowController.Listener() {
                        @Override public void onStage(String stage) {
                            // Do not place a modal over the game Surface; the game window owns the screen.
                            if ("dispatch".equals(stage)) {
                                mainHandler.post(() -> toast("Preparando GLFW e a JVM…"));
                            }
                        }

                        @Override public void onInputReady(AndroidJliLaunchService.InputSender sender) {
                            GlfwGameSurfaceView active = gameSurfaceView;
                            if (active != null && launchInProgress) {
                                gameInputSender = sender;
                                active.setTouchEventSink(sender::sendTouch);
                                android.graphics.Rect currentBuffer = active.getHolder().getSurfaceFrame();
                                if (currentBuffer != null && currentBuffer.width() > 0
                                        && currentBuffer.height() > 0) {
                                    sender.updateSurface(currentBuffer.width(), currentBuffer.height());
                                }
                                GameSessionOverlay overlay = gameSessionOverlay;
                                if (overlay != null) {
                                    overlay.setResolutionPercent(active.getResolutionPercent());
                                    overlay.appendLog("[Nexus] Entrada de toque e GLFW prontas.");
                                }
                            }
                        }

                        @Override public void onLog(String line) {
                            GameSessionOverlay overlay = gameSessionOverlay;
                            if (overlay != null && launchInProgress) overlay.appendLog(line);
                        }

                        @Override public void onFinished(LaunchFlowController.LaunchResult result) {
                            finishVanillaLaunch(result);
                        }
                    });
            handleRef.set(createdHandle);
            gameLaunchHandle = createdHandle;
        } catch (RuntimeException invalidInputs) {
            resetLaunchUi();
            restoreGameSurfaceView();
            showStyledDialog(new AlertDialog.Builder(this).setTitle("Entradas inválidas")
                    .setMessage(shortError(invalidInputs))
                    .setPositiveButton("Fechar", null).create());
        }
    }

    private void restoreGameSurfaceView() {
        restoringGameSurface = true;
        GlfwGameSurfaceView old = gameSurfaceView;
        gameSurfaceView = null;
        gameInputSender = null;
        gameLaunchHandle = null;
        gameSessionOverlay = null;
        if (root != null) setContentView(root);
        if (old != null) old.release();
        restoringGameSurface = false;
    }

    private RuntimeRegistry.Entry selectRuntimeForLaunch(int requiredJavaMajor) throws IOException {
        if (!"auto".equals(selectedRuntimeId)) {
            RuntimeRegistry.Entry chosen = null;
            for (RuntimeRegistry.Entry entry : runtimeEntries) {
                if (entry != null && selectedRuntimeId.equals(entry.id)) {
                    chosen = entry;
                    break;
                }
            }
            if (chosen == null || !chosen.validatedForUse || !chosen.deviceCompatible) {
                throw new IOException("O runtime escolhido não está autenticado e compatível nesta sessão. Atualize o diagnóstico e selecione um runtime válido.");
            }
            if (chosen.javaMajor != requiredJavaMajor) {
                throw new IOException("O runtime escolhido é Java " + chosen.javaMajor
                        + ", mas esta versão do Minecraft exige Java " + requiredJavaMajor
                        + ". Escolha Automático ou selecione o Java correto nas configurações.");
            }
            return runtimeManager.registry().select(chosen.id, requiredJavaMajor);
        }

        RuntimeRegistry.Entry preferred = null;
        for (RuntimeRegistry.Entry entry : runtimeEntries) {
            if (entry != null && entry.javaMajor == requiredJavaMajor
                    && entry.validatedForUse && entry.deviceCompatible) {
                preferred = entry;
                break;
            }
        }
        if (preferred == null) {
            throw new IOException("Nenhum runtime Java " + requiredJavaMajor
                    + " verificado e compatível nesta sessão. Instale um runtime verificado antes de jogar.");
        }
        return runtimeManager.registry().select(preferred.id, requiredJavaMajor);
    }

    private void finishVanillaLaunch(LaunchFlowController.LaunchResult result) {
        resetLaunchUi();
        restoreGameSurfaceView();
        boolean failure = result.error != null || (result.jliExitCode != null && result.jliExitCode.intValue() != 0);
        showStyledDialog(new AlertDialog.Builder(this)
                .setTitle(failure ? "Falha na inicialização" : "Despacho concluído")
                .setMessage(result.diagnostics)
                .setPositiveButton("Fechar", null).create());
    }

    private void resetLaunchUi() {
        launchInProgress = false;
        launchFlowStarted = false;
        if (launchDialog != null) { launchDialog.dismiss(); launchDialog = null; }
        if (launchWorker != null) { launchWorker.shutdownNow(); launchWorker = null; }
    }

    private String normalizeLoader(String value) {
        if (value != null) {
            for (String id : LOADER_IDS) if (id.equalsIgnoreCase(value.trim())) return id;
        }
        return LOADER_IDS[0];
    }
    private String selectedLoaderLabel() {
        for (int i = 0; i < LOADER_IDS.length; i++)
            if (LOADER_IDS[i].equals(selectedLoader)) return LOADER_LABELS[i];
        return LOADER_LABELS[0];
    }
    private String displayLoaderVersion() {
        return selectedLoaderVersion == null || selectedLoaderVersion.isEmpty() ? "" : " · " + selectedLoaderVersion;
    }
    private String valueOr(String value, String fallback) { return value == null || value.trim().isEmpty() ? fallback : value; }
    private String safeText(String value) { return value == null ? "" : value.trim(); }
    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_SHORT).show(); }

    private LinearLayout newSurface() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable surface = round(Color.rgb(23, 27, 35), 17);
        surface.setStroke(dp(1), Color.rgb(42, 49, 60));
        box.setBackground(surface);
        return box;
    }
    private LinearLayout card(ViewGroup parent) {
        LinearLayout box = newSurface();
        box.setPadding(dp(16), dp(13), dp(16), dp(13));
        parent.addView(box, margin(matchWrap(), 0, 0, 0, 10));
        return box;
    }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }
    private void addText(LinearLayout parent, String value, int size, int color, boolean bold) {
        TextView t = text(value, size, color, bold);
        t.setPadding(0, dp(3), 0, dp(3));
        parent.addView(t, matchWrap());
    }
    private void addSpacer(LinearLayout parent, int height) {
        View spacer = new View(this);
        parent.addView(spacer, new LinearLayout.LayoutParams(1, dp(height)));
    }
    private NexusActionButton actionButton(String label) { return makeButton(label, ACCENT, INK); }
    private NexusActionButton quietButton(String label) { return makeButton(label, Color.rgb(43, 47, 55), WHITE); }
    private NexusActionButton makeButton(String label, int background, int foreground) {
        NexusActionButton b = new NexusActionButton(this);
        b.setText(label);
        b.setTextColor(foreground);
        b.setTextSize(13);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setMinHeight(dp(48));
        b.setPadding(dp(12), dp(4), dp(12), dp(4));
        b.setBackground(buttonBackground(background));
        return b;
    }

    /** A lightweight in-app action control, not Android's themed Button widget. */
    private final class NexusActionButton extends TextView {
        NexusActionButton(android.content.Context context) {
            super(context);
            setGravity(Gravity.CENTER);
            setFocusable(true);
            setClickable(true);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName("android.widget.Button");
            info.setClickable(isClickable());
            info.setEnabled(isEnabled());
        }
    }

    private StateListDrawable buttonBackground(int color) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, round(Color.rgb(36, 39, 46), 14));
        states.addState(new int[]{android.R.attr.state_pressed}, round(color == ACCENT
                ? Color.rgb(112, 190, 224) : Color.rgb(60, 69, 80), 14));
        GradientDrawable focused = round(color, 14);
        focused.setStroke(dp(2), Color.rgb(183, 232, 255));
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{}, round(color, 14));
        return states;
    }

    private void styleInput(EditText input) {
        input.setTextColor(WHITE);
        input.setHintTextColor(MUTED);
        GradientDrawable field = round(Color.rgb(20, 23, 30), 10);
        field.setStroke(dp(1), Color.rgb(61, 76, 90));
        input.setBackground(field);
        input.setPadding(dp(12), dp(9), dp(12), dp(9));
    }

    private void styleDialog(AlertDialog dialog) {
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(round(CARD, 20));
            dialog.getWindow().setDimAmount(.68f);
        }
        int titleId = getResources().getIdentifier("alertTitle", "id", "android");
        TextView title = titleId == 0 ? null : dialog.findViewById(titleId);
        if (title != null) {
            title.setTextColor(WHITE);
            title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            title.setTextSize(18);
        }
        TextView message = dialog.findViewById(android.R.id.message);
        if (message != null) {
            message.setTextColor(MUTED);
            message.setTextSize(14);
        }
        styleDialogButton(dialog.getButton(AlertDialog.BUTTON_POSITIVE), ACCENT, INK);
        styleDialogButton(dialog.getButton(AlertDialog.BUTTON_NEGATIVE), Color.rgb(43, 47, 55), WHITE);
        styleDialogButton(dialog.getButton(AlertDialog.BUTTON_NEUTRAL), Color.rgb(43, 47, 55), WHITE);
        android.widget.ListView list = dialog.getListView();
        if (list != null) {
            list.setBackgroundColor(CARD);
            list.setDividerHeight(dp(1));
            list.setCacheColorHint(CARD);
        }
    }

    private void styleDialogButton(android.widget.Button button, int background, int foreground) {
        if (button == null) return;
        button.setTextColor(foreground);
        button.setAllCaps(false);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setMinHeight(dp(44));
        button.setBackground(buttonBackground(background));
    }

    private void showStyledDialog(AlertDialog dialog) {
        dialog.setOnShowListener(ignored -> styleDialog(dialog));
        dialog.show();
    }
    /** Original low-cost block landscape, drawn locally rather than using third-party artwork. */
    private final class PixelBanner extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        PixelBanner(android.content.Context context) {
            super(context);
            setWillNotDraw(false);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;
            paint.setShader(new LinearGradient(0, 0, w, h,
                    new int[]{Color.rgb(35, 82, 92), Color.rgb(31, 75, 82), Color.rgb(20, 38, 48)},
                    null, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, paint);
            paint.setShader(null);

            // Soft block clouds and a distant, abstract skyline.
            block(canvas, .08f, .15f, .17f, .24f, 0x778DE3E7);
            block(canvas, .15f, .10f, .24f, .19f, 0x668DE3E7);
            block(canvas, .58f, .18f, .67f, .26f, 0x558DE3E7);
            block(canvas, .64f, .13f, .73f, .21f, 0x558DE3E7);
            block(canvas, .49f, .36f, .55f, .67f, 0xFF315766);
            block(canvas, .55f, .29f, .61f, .67f, 0xFF3B6972);
            block(canvas, .61f, .42f, .68f, .67f, 0xFF294E5B);
            block(canvas, .69f, .33f, .75f, .68f, 0xFF37616B);
            block(canvas, .76f, .40f, .81f, .68f, 0xFF284956);
            block(canvas, .84f, .27f, .90f, .68f, 0xFF3A626A);
            block(canvas, .91f, .37f, .97f, .68f, 0xFF2B505D);

            // Layered block hills and a few geometric trees.
            block(canvas, 0, .63f, .32f, .82f, 0xFF346D54);
            block(canvas, .28f, .55f, .62f, .80f, 0xFF397653);
            block(canvas, .61f, .62f, 1, .83f, 0xFF2F654B);
            block(canvas, 0, .76f, 1, 1, 0xFF23473C);
            block(canvas, .07f, .57f, .12f, .73f, 0xFF654A36);
            block(canvas, .03f, .47f, .16f, .59f, 0xFF398254);
            block(canvas, .80f, .54f, .85f, .72f, 0xFF69513A);
            block(canvas, .76f, .43f, .89f, .57f, 0xFF3E8958);
            block(canvas, .91f, .59f, .95f, .73f, 0xFF654A36);
            block(canvas, .88f, .48f, .98f, .61f, 0xFF397B51);

            // Left-side vignette keeps the original headline legible.
            paint.setShader(new LinearGradient(0, 0, w * .77f, 0,
                    new int[]{0xD90A1118, 0x9C0A1118, 0x000A1118}, null, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, paint);
            paint.setShader(null);
        }

        private void block(Canvas canvas, float left, float top, float right, float bottom, int color) {
            paint.setColor(color);
            canvas.drawRect(left * getWidth(), top * getHeight(), right * getWidth(), bottom * getHeight(), paint);
        }
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }
    private int dp(float value) { return (int) (value * getResources().getDisplayMetrics().density + 0.5f); }
    private LinearLayout.LayoutParams matchWrap() { return new LinearLayout.LayoutParams(-1, -2); }
    private LinearLayout.LayoutParams wrapWrap() { return new LinearLayout.LayoutParams(-2, -2); }
    private LinearLayout.LayoutParams margin(LinearLayout.LayoutParams p, int left, int top, int right, int bottom) {
        p.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return p;
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("page", page);
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy() {
        stopGraphicsDiagnostic();
        curseForgeSessionKey = null;
        installGeneration++;
        runtimeScanGeneration++;
        modSearchGeneration++;
        if (runtimeScanOperation != null) runtimeScanOperation.cancel();
        runtimeScanOperation = null;
        if (runtimeManager != null) {
            runtimeManager.close();
            runtimeManager = null;
        }
        main.removeCallbacks(globalInstallPoll);
        if (installTask != null && installInProgress) installTask.cancel();
        if (accountSignInUi != null) accountSignInUi.close();
        if (worker != null) worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
