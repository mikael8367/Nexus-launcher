package br.com.nexuslauncher.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import br.com.nexuslauncher.data.CatalogClient;
import br.com.nexuslauncher.data.LoaderEntry;
import br.com.nexuslauncher.data.VersionEntry;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Interface inicial do Nexus Launcher; ainda não executa nem instala o jogo. */
public final class LauncherActivity extends Activity {
    private static final String PREFS = "nexus_launcher_preferences";
    // IDs correspond only to loaders currently listed by CatalogClient.
    private static final String[] LOADER_IDS = {"fabric", "quilt"};
    private static final String[] LOADER_LABELS = {"Fabric", "Quilt"};
    private static final int BG = Color.rgb(16, 17, 27);
    private static final int CARD = Color.rgb(29, 31, 47);
    private static final int MUTED = Color.rgb(164, 168, 190);
    private static final int WHITE = Color.rgb(245, 246, 255);
    private static final int PURPLE = Color.rgb(124, 92, 255);

    private final Handler main = new Handler(Looper.getMainLooper());
    private ExecutorService worker;
    private LinearLayout root, content, nav;
    private TextView statusText, pageTitle;
    private final TextView[] navItems = new TextView[4];
    private List<VersionEntry> versions = new ArrayList<>();
    private List<LoaderEntry> loaderVersions = new ArrayList<>();
    private String selectedGameVersion = "";
    private String selectedLoader = "fabric";
    private String selectedLoaderVersion = "";
    private String catalogMessage = "Catálogo aguardando carregamento";
    private String loaderCatalogMessage = "Selecione uma versão do Minecraft primeiro.";
    private int page = 0;
    private boolean animations = true;
    private boolean keepAwake = false;
    private boolean loadingVersions = false;
    private boolean loadingLoaderVersions = false;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "nexus-catalog");
            t.setDaemon(true);
            return t;
        });
        readPreferences();
        if (state != null) page = Math.max(0, Math.min(3, state.getInt("page", 0)));
        buildShell();
        showPage(page, false);
        refreshCatalog();
    }

    private void readPreferences() {
        android.content.SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        selectedGameVersion = p.getString("game_version", "");
        selectedLoader = normalizeLoader(p.getString("loader", "fabric"));
        selectedLoaderVersion = p.getString("loader_version", "");
        animations = p.getBoolean("animations", true);
        keepAwake = p.getBoolean("keep_awake", false);
        applyKeepAwake();
    }

    private void savePreferences() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("game_version", selectedGameVersion)
                .putString("loader", selectedLoader)
                .putString("loader_version", selectedLoaderVersion)
                .putBoolean("animations", animations)
                .putBoolean("keep_awake", keepAwake)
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
        root.setPadding(dp(22), dp(12), dp(22), dp(8));
        setContentView(root);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView brand = text("NEXUS  /  JAVA EDITION", 12, PURPLE, true);
        header.addView(brand, new LinearLayout.LayoutParams(0, dp(24), 1));
        pageTitle = text("Início", 15, WHITE, true);
        header.addView(pageTitle);
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(34)));

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));

        nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER);
        nav.setPadding(dp(5), dp(5), dp(5), dp(4));
        nav.setBackground(round(CARD, 22));
        String[] names = {"⌂  Início", "▤  Versões", "◇  Mod loaders", "⚙  Configurações"};
        for (int i = 0; i < names.length; i++) {
            final int target = i;
            TextView item = text(names[i], 11, MUTED, true);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(5), 0, dp(5), 0);
            item.setOnClickListener(v -> showPage(target, true));
            navItems[i] = item;
            nav.addView(item, new LinearLayout.LayoutParams(0, dp(43), 1));
        }
        root.addView(nav, new LinearLayout.LayoutParams(-1, dp(53)));
    }

    private void showPage(int target, boolean animate) {
        page = target;
        String[] titles = {"Início", "Versões", "Mod loaders", "Configurações"};
        pageTitle.setText(titles[target]);
        for (int i = 0; i < navItems.length; i++) {
            navItems[i].setTextColor(i == target ? WHITE : MUTED);
            navItems[i].setBackground(i == target ? round(PURPLE, 16) : null);
        }
        content.removeAllViews();
        if (target == 0) drawHome();
        else if (target == 1) drawVersions();
        else if (target == 2) drawLoaders();
        else drawSettings();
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
        LinearLayout hero = card(col);
        hero.setBackground(roundGradient(new int[]{Color.rgb(49, 43, 91), Color.rgb(31, 34, 58)}, 22));
        addText(hero, "Seu próximo mundo começa aqui", 23, WHITE, true);
        addText(hero, "Uma base para organizar versões e loaders do Minecraft Java no Android.", 13, MUTED, false);
        addSpacer(hero, 13);
        addChip(hero, "PROTÓTIPO  •  NÃO EXECUTA O JOGO");
        addSpacer(col, 4);
        LinearLayout selections = card(col);
        addText(selections, "CONFIGURAÇÃO ATUAL", 11, MUTED, true);
        addSpacer(selections, 8);
        Button versionButton = actionButton("Versão: " + valueOr(selectedGameVersion, "não selecionada"));
        versionButton.setOnClickListener(v -> showPage(1, true));
        selections.addView(versionButton, matchWrap());
        Button loaderButton = actionButton("Loader: " + selectedLoaderLabel() + displayLoaderVersion());
        loaderButton.setOnClickListener(v -> showPage(2, true));
        selections.addView(loaderButton, margin(matchWrap(), 0, 8, 0, 0));
        addSpacer(col, 4);
        LinearLayout info = card(col);
        addText(info, "STATUS DO CATÁLOGO", 11, MUTED, true);
        statusText = text(catalogMessage, 13, WHITE, false);
        statusText.setPadding(0, dp(8), 0, 0);
        info.addView(statusText);
        addSpacer(info, 4);
        addText(info, "Nenhum download ou suporte a runtime está disponível nesta etapa.", 12, MUTED, false);
        addSpacer(col, 4);
        Button play = actionButton("▶   Jogar");
        play.setOnClickListener(v -> showNotImplemented());
        col.addView(play, margin(matchWrap(), 0, 0, 0, 12));
    }

    private void drawVersions() {
        ScrollView s = pageScroll();
        LinearLayout col = column(s);
        LinearLayout box = card(col);
        addText(box, "VERSÕES DO JOGO", 18, WHITE, true);
        addText(box, "Escolha uma versão listada pelo catálogo. A seleção fica salva neste aparelho.", 12, MUTED, false);
        addSpacer(box, 12);
        Button choose = actionButton("Selecionar versão");
        choose.setOnClickListener(v -> chooseGameVersion());
        box.addView(choose, matchWrap());
        addSpacer(box, 8);
        addText(box, "Selecionada: " + valueOr(selectedGameVersion, "nenhuma"), 13, WHITE, true);
        addSpacer(box, 6);
        addText(box, catalogMessage, 12, MUTED, false);
        Button retry = quietButton("Atualizar lista");
        retry.setOnClickListener(v -> refreshCatalog());
        box.addView(retry, margin(matchWrap(), 0, 8, 0, 0));
        addSpacer(col, 4);
        LinearLayout note = card(col);
        addText(note, "Sobre esta etapa", 14, WHITE, true);
        addText(note, "A seleção não baixa arquivos nem garante compatibilidade. O resultado depende do cliente de catálogo integrado.", 12, MUTED, false);
    }

    private void drawLoaders() {
        ScrollView s = pageScroll();
        LinearLayout col = column(s);
        LinearLayout box = card(col);
        addText(box, "MOD LOADERS", 18, WHITE, true);
        addText(box, "Selecione uma família de loader e, se o catálogo responder, uma versão disponível.", 12, MUTED, false);
        addSpacer(box, 10);
        for (int i = 0; i < LOADER_LABELS.length; i++) {
            final int ix = i;
            Button b = selectedLoader.equals(LOADER_IDS[i]) ? actionButton(LOADER_LABELS[i] + "  ✓") : quietButton(LOADER_LABELS[i]);
            b.setOnClickListener(v -> {
                selectedLoader = LOADER_IDS[ix];
                selectedLoaderVersion = "";
                loaderVersions.clear();
                loaderCatalogMessage = "Consultando catálogo…";
                savePreferences();
                showPage(2, false);
                refreshLoaderVersions();
            });
            box.addView(b, margin(matchWrap(), 0, 4, 0, 0));
        }
        addSpacer(box, 9);
        Button pick = actionButton("Versão do loader: " + valueOr(selectedLoaderVersion, "não selecionada"));
        pick.setOnClickListener(v -> chooseLoaderVersion());
        box.addView(pick, matchWrap());
        addText(box, loadingLoaderVersions ? "Consultando catálogo…" : loaderMessage(), 12, MUTED, false);
        addSpacer(col, 4);
        LinearLayout note = card(col);
        addText(note, "Compatibilidade ainda não validada", 14, WHITE, true);
        addText(note, "Este catálogo lista builds de Fabric e Quilt. Forge/NeoForge ainda não têm integração aqui; listar uma versão não instala nem executa o loader.", 12, MUTED, false);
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
        addSpacer(col, 4);
        LinearLayout about = card(col);
        addText(about, "Nexus Launcher · 0.1.0", 14, WHITE, true);
        addText(about, "Interface experimental. Login, runtime Java, instalação e downloads ainda não implementados.", 12, MUTED, false);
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
                    if (selectedGameVersion.isEmpty() && !versions.isEmpty() && versions.get(0) != null)
                        selectedGameVersion = safeText(versions.get(0).id);
                    catalogMessage = versions.isEmpty() ? "Catálogo respondeu sem versões." : "" + versions.size() + " versões carregadas.";
                    savePreferences();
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
                });
            } catch (IOException | RuntimeException e) {
                postLoaderError(e, game, loader);
            }
        });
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
            if (savedScroll > 0) {
                content.post(() -> {
                    if (page == visiblePage && content.getChildCount() > 0
                            && content.getChildAt(0) instanceof ScrollView) {
                        ((ScrollView) content.getChildAt(0)).scrollTo(0, savedScroll);
                    }
                });
            }
        }
    }

    private String loaderMessage() {
        if (selectedGameVersion.isEmpty()) return "Selecione uma versão do Minecraft primeiro.";
        return loaderCatalogMessage;
    }

    private void chooseGameVersion() {
        if (versions.isEmpty()) {
            toast("Ainda não há versões carregadas. Tente atualizar a lista.");
            return;
        }
        List<VersionEntry> valid = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (VersionEntry v : versions) {
            if (v == null || safeText(v.id).isEmpty()) continue;
            valid.add(v);
            String type = safeText(v.type);
            labels.add(v.id + (type.isEmpty() ? "" : "  ·  " + type));
        }
        if (labels.isEmpty()) { toast("O catálogo não trouxe versões válidas."); return; }
        new AlertDialog.Builder(this).setTitle("Escolher versão")
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    selectedGameVersion = valid.get(which).id;
                    selectedLoaderVersion = "";
                    loaderVersions.clear();
                    loaderCatalogMessage = "Consultando catálogo…";
                    savePreferences();
                    refreshLoaderVersions();
                    showPage(page, false);
                }).setNegativeButton("Cancelar", null).show();
    }

    private void chooseLoaderVersion() {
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
        new AlertDialog.Builder(this).setTitle("Escolher " + selectedLoader)
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    selectedLoaderVersion = valid.get(which).version;
                    savePreferences();
                    showPage(page, false);
                }).setNegativeButton("Cancelar", null).show();
    }

    private void showNotImplemented() {
        new AlertDialog.Builder(this).setTitle("Ainda não é possível jogar")
                .setMessage("Este protótipo ainda não implementa login nem o runtime/motor Java necessário para iniciar o Minecraft. Nenhum jogo será iniciado ou baixado.")
                .setPositiveButton("Entendi", null).show();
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
        return selectedLoaderVersion.isEmpty() ? "" : " · " + selectedLoaderVersion;
    }
    private String valueOr(String value, String fallback) { return value == null || value.trim().isEmpty() ? fallback : value; }
    private String safeText(String value) { return value == null ? "" : value.trim(); }
    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_SHORT).show(); }

    private LinearLayout card(ViewGroup parent) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(13), dp(16), dp(13));
        box.setBackground(round(CARD, 20));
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
    private void addChip(LinearLayout parent, String label) {
        TextView chip = text(label, 10, Color.rgb(220, 211, 255), true);
        chip.setPadding(dp(11), dp(7), dp(11), dp(7));
        chip.setBackground(round(Color.rgb(71, 59, 128), 16));
        parent.addView(chip, wrapWrap());
    }
    private void addSpacer(LinearLayout parent, int height) {
        View spacer = new View(this);
        parent.addView(spacer, new LinearLayout.LayoutParams(1, dp(height)));
    }
    private Button actionButton(String label) { return makeButton(label, PURPLE, WHITE); }
    private Button quietButton(String label) { return makeButton(label, Color.rgb(43, 45, 64), WHITE); }
    private Button makeButton(String label, int background, int foreground) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(foreground);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setMinHeight(dp(44));
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setBackground(round(background, 14));
        return b;
    }
    private GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }
    private GradientDrawable roundGradient(int[] colors, int radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors);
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
        if (worker != null) worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
