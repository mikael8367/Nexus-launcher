# Integracao grafica (fase de fundacao)

Estado documentado em dezembro de 2026. Este modulo entrega a fundacao real da
camada grafica descrita no README ("Graficos, audio e entrada"), com limites
honestos: nada aqui renderiza Minecraft e nada aqui esta conectado a uma JVM.

## O que esta implementado

- EglSurfaceStateMachine: regras puras do ciclo de vida da superficie
  (IDLE, SURFACE_AVAILABLE, EGL_READY, RENDERING, PAUSED, RELEASED),
  host-testable e sem classes Android.
- EglCore: gerenciamento real de EGL via EGL14. Inicializa o display, escolhe
  configuracao RGB8/depth 24 renderizavel em OpenGL ES 2, cria o contexto,
  cria superficie de janela a partir de um Surface Android, faz makeCurrent,
  faz swap e encerra tudo corretamente. Reporta os bits de client API
  (ES2/ES3) da configuracao escolhida.
- GameWindowSurface: SurfaceView com thread de render dedicada
  (nexus-gl-render) que e a unica dona do contexto EGL. Ciclo de vida completo
  (created/changed/destroyed), frame de diagnostico (clear + viewport + swap),
  teardown executado na thread EGL e espera que preserva a interrupcao sem
  liberar a Surface antes do fim do teardown. Isso ainda precisa de validacao
  em dispositivo; nao prova renderizacao do Minecraft.
- Gl4esProbeBridge + graphics_gl4es_probe.cpp: carrega a libgl4es_114.so
  empacotada via dlopen e verifica, por dlsym + dladdr + inode, quais pontos
  de entrada OpenGL obrigatorios ela exporta. Nenhuma funcao GL e chamada:
  chamar desktop-GL sem contexto EGL corrente e comportamento indefinido.
- GraphicsPreflight: avaliador host-testable de bloqueios (ABI arm64, presenca
  da lib, client API ES2, configuracao renderizavel, superficie disponivel),
  no mesmo estilo dos prefights do pacote runtime. O teste pode ser iniciado
  manualmente em Configurações > Diagnóstico gráfico.
- Self-tests host (JDK 8) para a maquina de estados e o preflight, incluidos
  em scripts/run-jdk8-self-tests.sh.

## O que AINDA falta (e por que)

- Integracao com a JVM: o contexto EGL e criado na thread nexus-gl-render;
  quando a JVM existir, o thread que executa o loop do jogo precisara receber
  makeCurrent desse contexto (mesma thread) antes de qualquer chamada GL.
- Janela do Minecraft: o jogo usa GLFW via LWJGL. E necessario substituir ou
  adaptar essa camada (janela, eventos, ciclo de vida) para Android, seguindo
  a referencia do MojoLauncher preservada em third_party.
- Chamadas OpenGL do jogo: o GL4ES traduz desktop-GL para GLES, mas ainda nao
  ha linkage entre a JVM/LWJGL e a libgl4es_114.so.
- Empacotamento nativo: o CMake atual compila somente `nexus_jvm_probe` e nao
  liga EGL/GLESv2/Android nem fornece a biblioteca GL4ES. A arvore consultada
  inclui `jniLibs/arm64-v8a/libgl4es_114.so` (2.665.608 bytes no commit
  base desta branch). Sua presença e o probe de símbolos não demonstram origem,
  licença, chamadas GL funcionais nem ligação com o jogo. O probe não substitui
  o backend; ainda não existe caminho de renderização desktop-GL funcional.
- Janela/eventos e input: nao ha adaptador GLFW/LWJGL conectado. O tracker de
  ponteiro e apenas logica pura; teclado, mouse, toque e gamepad ainda nao
  chegam a uma fila de eventos consumida pelo jogo.
- Audio: OpenAL Soft 1.24.3 agora e compilado pelo CMake para ARM64 com backend
  OpenSL ES e sem Oboe; a versao de origem e validada por commit SHA. O processo
  JLI carrega libopenal.so e executa um smoke test nativo que abre e fecha o
  dispositivo OpenAL Android antes de iniciar a JVM. Isso verifica o backend
  OpenSL ES no aparelho quando o serviço JLI é executado, mas ainda não liga o
  binding OpenAL do LWJGL nem prova reprodução de som no Minecraft.
- Integração de jogo: o item em Configurações instancia GameWindowSurface
  apenas para o teste gráfico opt-in. Ele continua fora do fluxo normal do
  launcher e não é fornecido à JVM nem ao GLFW/LWJGL.

## Papel do GL4ES e alcance por versao

O GL4ES permite traduzir chamadas OpenGL (ate aproximadamente GL 2.1) para
OpenGL ES em dispositivos moveis. Na pratica isso cobre Minecraft ate a 1.16.5
(que roda com o runtime Java 8 inspecionado no projeto). Versoes 1.17+ exigem
GL 3.2 e uma estrategia diferente (por exemplo Zink sobre Vulkan), fora do
escopo desta fase e coerente com os runtimes Java 17/21 apenas preservados.

## Alteracoes desta branch

- `GameWindowSurface` agora aplica `glViewport` ao tamanho reportado pela
  Surface, executa teardown sincronizado na thread proprietaria do EGL e nao
  abandona a espera de `surfaceDestroyed` por causa de uma interrupcao.
- `release()` tornou-se idempotente e evita aguardar a si proprio quando
  chamado pela thread de renderizacao. Eventos tardios apos `RELEASED` sao
  ignorados.
- Essas alteracoes endurecem o host EGL de diagnostico; nao conectam JVM,
  GLFW/LWJGL, GL4ES, audio ou input ao Minecraft.

## Como validar

- Host: sh scripts/run-jdk8-self-tests.sh (inclui os novos testes).
- Dispositivo: compilar o APK debug via workflow manual e exercitar o
  GameWindowSurface. Sem dispositivo real, nada aqui e declarado funcional.

## Proximos passos

1. Validar o smoke test em aparelhos ARM64 distintos e adicionar testes Android instrumentados.
2. Definir a estrategia de janela (LWJGL substituido por implementacao
   GLFW-like Android, reaproveitando a referencia do MojoLauncher).
3. Vincular makeCurrent ao thread da JVM futura, com pre-flights obrigatorios.
4. Empacotar e validar GL4ES ARM64 de origem/licenca verificadas e implementar
   o backend LWJGL/GLFW Android com chamadas GL no contexto EGL da thread do jogo.
5. Ligar drainGameInput() ao backend GLFW/LWJGL e validar toque, mouse, teclado
   e gamepad no Minecraft real.
6. Ligar o binding OpenAL do LWJGL ao OpenAL Soft, abrir/fechar o dispositivo
   Android corretamente e validar som real no jogo.
7. Adicionar testes Android instrumentados e validar em aparelho ARM64.
6. Decidir renderer por faixa de versao (GL4ES para alvo OpenGL 2.1; backend
   moderno separado para versoes que exigem OpenGL 3.2+).
