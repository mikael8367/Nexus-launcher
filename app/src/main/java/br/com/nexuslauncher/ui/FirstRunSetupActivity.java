package br.com.nexuslauncher.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import br.com.nexuslauncher.game.runtime.PinnedPojavRuntimeInstaller;
import br.com.nexuslauncher.game.runtime.RuntimeDiskSpace;
import br.com.nexuslauncher.game.runtime.RuntimeManager;
import br.com.nexuslauncher.game.runtime.RuntimeRegistry;
import br.com.nexuslauncher.game.runtime.VerifiedRuntimeInstaller;
import br.com.nexuslauncher.graphics.RendererCacheManager;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * First-launch setup. It installs only pinned Java ARM64 packages and clearly distinguishes
 * packaged probes from renderers/backends that still require a real integration.
 */
public final class FirstRunSetupActivity extends Activity {
    private static final int[] JAVA_MAJORS = {8, 17, 21, 25};
    private static final long REQUIRED_SPACE = 2L * 1024L * 1024L * 1024L;
    private static final long SPACE_MARGIN = 256L * 1024L * 1024L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<TextView> javaRows = new ArrayList<>();
    private final List<String> javaStates = new ArrayList<>();
    private RuntimeManager runtimeManager;
    private LinearLayout content;
    private TextView headline;
    private TextView overallStatus;
    private ProgressBar overallProgress;
    private ProgressBar currentProgress;
    private TextView currentStatus;
    private Button retryButton;
    private Button continueButton;
    private int currentIndex;
    private int completedCount;
    private boolean installing;
    private boolean waitingForRetry;
    private boolean finished;

    private final Executor mainExecutor = new Executor() {
        @Override public void execute(Runnable command) { main.post(command); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.rgb(12, 14, 19));
        getWindow().setNavigationBarColor(Color.rgb(12, 14, 19));
        buildUi();
        prepareRendererCache();
        startSetup();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.rgb(12, 14, 19));
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(18), dp(16), dp(18), dp(18));
        scroll.addView(outer, new ScrollView.LayoutParams(-1, -2));

        TextView brand = label("NEXUS LAUNCHER  /  PREPARAÇÃO INICIAL", 12, Color.rgb(137, 213, 246), true);
        outer.addView(brand, match());
        headline = label("Preparando o ambiente Android", 22, Color.WHITE, true);
        outer.addView(headline, margin(match(), 0, 9, 0, 0));
        TextView intro = label(
                "Na primeira abertura, o launcher baixa e valida os quatro runtimes Java ARM64 solicitados. "
                + "Os arquivos são verificados antes da extração. A instalação não significa que o Minecraft já inicia.",
                13, Color.rgb(184, 194, 205), false);
        outer.addView(intro, margin(match(), 0, 7, 0, 12));

        LinearLayout progressCard = card();
        progressCard.addView(label("PROGRESSO GERAL", 11, Color.rgb(137, 213, 246), true), match());
        overallProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        overallProgress.setMax(JAVA_MAJORS.length);
        progressCard.addView(overallProgress, margin(match(), 0, 8, 0, 5));
        overallStatus = label("Aguardando verificação do dispositivo…", 12, Color.WHITE, false);
        progressCard.addView(overallStatus, match());
        outer.addView(progressCard, margin(match(), 0, 0, 0, 9));

        LinearLayout javaCard = card();
        javaCard.addView(label("RUNTIMES JAVA ANDROID ARM64", 13, Color.WHITE, true), match());
        for (int major : JAVA_MAJORS) {
            TextView row = label("Java " + major + "  ·  aguardando", 12,
                    Color.rgb(184, 194, 205), false);
            row.setPadding(0, dp(7), 0, dp(7));
            javaRows.add(row);
            javaStates.add("aguardando");
            javaCard.addView(row, match());
        }
        outer.addView(javaCard, margin(match(), 0, 0, 0, 9));

        LinearLayout currentCard = card();
        currentCard.addView(label("COMPONENTE ATUAL", 11, Color.rgb(137, 213, 246), true), match());
        currentProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        currentProgress.setIndeterminate(true);
        currentCard.addView(currentProgress, margin(match(), 7, 0, 0, 0));
        currentStatus = label("Preparando downloads…", 11, Color.rgb(184, 194, 205), false);
        currentCard.addView(currentStatus, margin(match(), 6, 0, 0, 0));
        outer.addView(currentCard, margin(match(), 0, 0, 0, 9));

        LinearLayout renderCard = card();
        renderCard.addView(label("RENDERIZADORES E BIBLIOTECAS", 13, Color.WHITE, true), match());
        addComponentRow(renderCard, "Holy GL4ES", "Biblioteca incluída no app; a integração com a janela do Minecraft ainda não foi validada.");
        addComponentRow(renderCard, "OpenAL Soft", "Biblioteca ARM64 incluída; áudio dentro do Minecraft ainda não foi validado.");
        addComponentRow(renderCard, "LTW", "Pendente: backend Android e integração com a superfície de jogo.");
        addComponentRow(renderCard, "Zink", "Pendente: backend Vulkan/Mesa e validação do driver do dispositivo.");
        addComponentRow(renderCard, "MobileGlues", "Cache privado limitado a 100 MiB preparado; biblioteca nativa e integração com o renderer ainda pendentes.");
        addComponentRow(renderCard, "GLFW / LWJGL / entrada", "Pendente: janela Android, eventos de toque/teclado/controle e bindings reais.");
        outer.addView(renderCard, margin(match(), 0, 0, 0, 9));

        TextView caution = label(
                "O instalador não apaga runtimes existentes. Os componentes gráficos pendentes não serão marcados como instalados. "
                + "É possível continuar para o launcher mesmo quando um download falhar.",
                11, Color.rgb(184, 194, 205), false);
        outer.addView(caution, margin(match(), 0, 0, 0, 10));

        retryButton = new Button(this);
        retryButton.setText("Tentar novamente");
        retryButton.setVisibility(View.GONE);
        retryButton.setOnClickListener(v -> retryCurrent());
        outer.addView(retryButton, margin(match(), 0, 0, 0, 7));

        continueButton = new Button(this);
        continueButton.setText("Continuar para o launcher");
        continueButton.setEnabled(false);
        continueButton.setOnClickListener(v -> finishSetup());
        outer.addView(continueButton, match());

        content = outer;
        setContentView(scroll);
    }

    /**
     * Prepares only the dedicated MobileGlues cache area. This does not install or activate
     * MobileGlues; renderer integration remains explicitly pending until a compatible native
     * package and GL bridge are present and validated.
     */
    private void prepareRendererCache() {
        try {
            File cache = new File(getFilesDir(), "renderer-cache/mobileglues");
            RendererCacheManager manager = new RendererCacheManager(cache);
            RendererCacheManager.TrimResult result = manager.trimToLimit();
            overallStatus.setText("Cache MobileGlues reservado: limite de 100 MiB. "
                    + result.entriesRemoved + " entrada(s) antiga(s) removida(s) somente do cache dedicado.");
        } catch (IOException | RuntimeException error) {
            overallStatus.setText("Cache gráfico não preparado: " + shortError(error));
        }
    }

    private void startSetup() {
        if (installing || finished) return;
        if (Build.VERSION.SDK_INT < 23 || !VerifiedRuntimeInstaller.deviceSupportsArm64()) {
            headline.setText("Dispositivo incompatível com este pacote");
            overallStatus.setText("É necessário Android API 23+ e ABI arm64-v8a. Nenhum arquivo foi instalado.");
            currentStatus.setText("Instalação automática indisponível neste dispositivo.");
            currentProgress.setIndeterminate(false);
            currentProgress.setProgress(0);
            continueButton.setEnabled(true);
            return;
        }

        if (runtimeManager != null) {
            runtimeManager.close();
            runtimeManager = null;
        }
        File root = new File(getFilesDir(), "runtimes");
        RuntimeDiskSpace.Check disk = RuntimeDiskSpace.inspect(root, REQUIRED_SPACE, SPACE_MARGIN);
        if (!disk.measured || !disk.enough) {
            headline.setText("Espaço insuficiente para preparar todos os runtimes");
            overallStatus.setText(disk.diagnostic + " Necessário reservar até aproximadamente 2,25 GiB.");
            currentStatus.setText("Libere espaço e toque em Tentar novamente, ou continue sem os runtimes.");
            currentProgress.setIndeterminate(false);
            currentProgress.setProgress(0);
            retryButton.setVisibility(View.VISIBLE);
            continueButton.setEnabled(true);
            return;
        }

        try {
            runtimeManager = new RuntimeManager(this, root);
        } catch (IOException | RuntimeException error) {
            headline.setText("Não foi possível abrir o instalador");
            overallStatus.setText(shortError(error));
            currentStatus.setText("O launcher pode ser aberto sem a preparação automática.");
            continueButton.setEnabled(true);
            return;
        }
        currentIndex = 0;
        completedCount = 0;
        overallStatus.setText("Revalidando instalações anteriores com recibos protegidos…");
        runtimeManager.refreshAsync(mainExecutor, new RuntimeManager.Callback<List<RuntimeRegistry.Entry>>() {
            @Override public void onComplete(List<RuntimeRegistry.Entry> result, Exception error) {
                if (finished || isFinishing() || isDestroyed()) return;
                if (error != null) {
                    headline.setText("Não foi possível verificar os runtimes existentes");
                    currentStatus.setText(shortError(error));
                    overallStatus.setText("Nenhum runtime existente foi autorizado.");
                    retryButton.setVisibility(View.VISIBLE);
                    continueButton.setEnabled(true);
                    return;
                }
                for (int i = 0; i < JAVA_MAJORS.length; i++) {
                    int major = JAVA_MAJORS[i];
                    RuntimeRegistry.Entry trusted = null;
                    if (result != null) {
                        for (RuntimeRegistry.Entry entry : result) {
                            if (entry.javaMajor == major && entry.validatedForUse) {
                                trusted = entry;
                                break;
                            }
                        }
                    }
                    File existing = new File(root, "nexus-pojav-java-" + major + "-arm64-v1");
                    if (trusted != null) {
                        setJavaState(i, "instalado e autenticado");
                        completedCount++;
                    } else if (existing.exists()) {
                        // Preserve unknown data. A directory without a valid Keystore receipt is
                        // not trusted and will never be overwritten by the automatic installer.
                        setJavaState(i, "pasta existente sem recibo válido; preservada");
                        completedCount++;
                    }
                }
                updateOverall();
                installNext();
            }
        });
    }

    private void installNext() {
        if (finished || installing) return;
        while (currentIndex < JAVA_MAJORS.length) {
            final int index = currentIndex;
            final int major = JAVA_MAJORS[index];
            String state = javaStates.get(index);
            if (!"aguardando".equals(state)) {
                currentIndex++;
                continue;
            }
            installing = true;
            waitingForRetry = false;
            retryButton.setVisibility(View.GONE);
            continueButton.setEnabled(false);
            headline.setText("Instalando Java " + major);
            currentStatus.setText("Conectando à origem oficial e conferindo SHA-256…");
            currentProgress.setIndeterminate(true);
            setJavaState(index, "baixando e validando");
            updateOverall();
            runtimeManager.installPinnedPojavAsync(major, new PinnedPojavRuntimeInstaller.Listener() {
                @Override public void onProgress(int version, String phase, long complete, long total) {
                    main.post(() -> {
                        if (finished || currentIndex != index) return;
                        currentStatus.setText("Java " + version + ": " + phase);
                        if (total > 0) {
                            currentProgress.setIndeterminate(false);
                            currentProgress.setMax(1000);
                            currentProgress.setProgress((int) Math.min(1000L, complete * 1000L / total));
                        } else {
                            currentProgress.setIndeterminate(true);
                        }
                    });
                }
            }, mainExecutor, new RuntimeManager.Callback<RuntimeRegistry.Entry>() {
                @Override public void onComplete(RuntimeRegistry.Entry result, Exception error) {
                    if (finished || currentIndex != index) return;
                    installing = false;
                    if (error != null || result == null) {
                        String message = error == null ? "resultado vazio" : shortError(error);
                        setJavaState(index, "falhou: " + message);
                        headline.setText("Falha ao instalar Java " + major);
                        currentStatus.setText(message + ". O launcher preservou arquivos existentes.");
                        waitingForRetry = true;
                        retryButton.setVisibility(View.VISIBLE);
                        continueButton.setEnabled(true);
                    } else {
                        setJavaState(index, "instalado, validado e recibo protegido salvo");
                        completedCount++;
                        currentIndex++;
                        currentProgress.setIndeterminate(false);
                        currentProgress.setMax(100);
                        currentProgress.setProgress(100);
                        currentStatus.setText("Java " + major + " instalado. A execução da JVM ainda requer validação separada.");
                        updateOverall();
                        main.postDelayed(() -> installNext(), 350L);
                    }
                }
            });
            return;
        }
        installing = false;
        waitingForRetry = false;
        headline.setText("Preparação de runtimes concluída");
        currentStatus.setText("Os arquivos Java concluídos foram validados e registrados nesta sessão. Renderizadores pendentes continuam desativados.");
        currentProgress.setIndeterminate(false);
        currentProgress.setMax(100);
        currentProgress.setProgress(100);
        overallStatus.setText(completedCount + " de " + JAVA_MAJORS.length
                + " pacotes Java concluídos ou preservados. Consulte os itens gráficos pendentes abaixo.");
        continueButton.setEnabled(true);
    }

    private void retryCurrent() {
        if (installing || finished) return;
        retryButton.setVisibility(View.GONE);
        if (runtimeManager == null) {
            startSetup();
            return;
        }
        if (currentIndex < JAVA_MAJORS.length && waitingForRetry) {
            javaStates.set(currentIndex, "aguardando");
            javaRows.get(currentIndex).setText("Java " + JAVA_MAJORS[currentIndex] + "  ·  aguardando nova tentativa");
            waitingForRetry = false;
            installNext();
        } else {
            startSetup();
        }
    }

    private void finishSetup() {
        if (finished) return;
        finished = true;
        getSharedPreferences("nexus_launcher_preferences", MODE_PRIVATE).edit()
                .putBoolean("first_run_setup_complete", true).apply();
        if (runtimeManager != null) runtimeManager.close();
        startActivity(new Intent(this, LauncherActivity.class));
        finish();
    }

    private void setJavaState(int index, String state) {
        javaStates.set(index, state);
        javaRows.get(index).setText("Java " + JAVA_MAJORS[index] + "  ·  " + state);
    }

    private void updateOverall() {
        overallProgress.setProgress(completedCount);
        overallStatus.setText(completedCount + " de " + JAVA_MAJORS.length + " runtimes concluídos ou preservados.");
    }

    private void addComponentRow(LinearLayout parent, String name, String details) {
        TextView row = label(name + "  ·  " + details, 11, Color.rgb(184, 194, 205), false);
        row.setPadding(0, dp(6), 0, dp(6));
        parent.addView(row, match());
    }

    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(13), dp(12), dp(13), dp(12));
        box.setBackground(round(Color.rgb(24, 27, 34), 16));
        return box;
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        text.setGravity(Gravity.CENTER_VERTICAL);
        return text;
    }

    private LinearLayout.LayoutParams match() { return new LinearLayout.LayoutParams(-1, -2); }

    private LinearLayout.LayoutParams margin(LinearLayout.LayoutParams params,
            int left, int top, int right, int bottom) {
        params.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return params;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private android.graphics.drawable.GradientDrawable round(int color, int radiusDp) {
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radiusDp));
        return shape;
    }

    private String shortError(Throwable error) {
        if (error == null) return "erro desconhecido";
        String message = error.getMessage();
        if (message == null || message.trim().length() == 0) return error.getClass().getSimpleName();
        if (message.length() > 220) message = message.substring(0, 220);
        return message;
    }
}
