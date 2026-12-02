# Integração gráfica e de áudio (fundação Android)

Estado documentado em dezembro de 2026. Esta camada fornece componentes reais de EGL, probes nativos, OpenAL Soft e entrada Android normalizada. **Ela ainda não renderiza Minecraft e não está conectada ao loop da JVM/LWJGL.**

## O que está implementado

- **EglSurfaceStateMachine:** regras puras do ciclo de vida da superfície, testáveis no host sem Android.
- **EglCore:** inicialização EGL14, seleção de configuração RGB8/depth, contexto OpenGL ES 2, superfície de janela, makeCurrent, swap e encerramento. O bit ES3 é consultado sem depender de constantes ausentes em versões antigas do wrapper Android.
- **GameWindowSurface:** SurfaceView de diagnóstico opt-in na aba Configurações > Diagnóstico gráfico. Possui thread de render dedicada, ciclo de vida sincronizado e quadro de teste clear/swap. A tela não é uma janela do Minecraft.
- **Entrada Android:** GameInputController é conectado à superfície de diagnóstico e normaliza toque, teclado e gamepad numa fila. O método drainGameInput() está disponível, mas o backend GLFW/LWJGL ainda não consome essa fila.
- **GL4ES:** Gl4esProbeBridge e graphics_gl4es_probe.cpp verificam a biblioteca empacotada por dlopen, dlsym, dladdr e inode. O probe não chama funções GL nem comprova renderização do jogo.
- **Áudio:** OpenAL Soft 1.24.3 é compilado para ARM64 com backend OpenSL ES. OpenALRuntime e o probe JNI implementam carregamento e teste nativo de abrir/fechar dispositivo. O serviço JLI contém essa verificação, mas o fluxo normal permanece bloqueado antes do JLI até a validação das dependências nativas; portanto, o teste ainda não foi confirmado numa inicialização real do Minecraft.
- **GraphicsPreflight:** verifica pré-condições como ABI ARM64, biblioteca presente, client API ES2, configuração renderizável e superfície disponível.
- **Testes:** testes host JDK 8 para EGL state machine, preflight, fila de entrada e render thread. O workflow Android também compila Java e CMake e verifica os símbolos JNI/OpenAL ARM64.

## O que ainda falta para iniciar Minecraft

1. Conectar a thread da JVM ao contexto EGL e garantir que makeCurrent ocorra na mesma thread que executa o loop do jogo.
2. Implementar/adaptar a janela GLFW para Android e conectar os eventos Android ao backend real do LWJGL.
3. Fazer o LWJGL chamar GL4ES no contexto EGL correto; o probe atual só verifica símbolos.
4. Conectar o binding OpenAL do LWJGL ao OpenAL Soft e validar áudio dentro do Minecraft.
5. Empacotar e validar todas as bibliotecas nativas requeridas pelo jogo. O AndroidNativeLaunchGate mantém o fluxo JLI em modo fail-closed enquanto isso não estiver comprovado.

## Limites e compatibilidade

GL4ES é uma rota para chamadas OpenGL até aproximadamente 2.1, adequada como alvo para versões antigas do Minecraft. Versões que exigem OpenGL 3.2+ precisam de uma estratégia moderna separada, como Zink/Vulkan, ainda não integrada.

Os runtimes Java 8, 17, 21 e 25 são reconhecidos pela infraestrutura de metadados/validação, mas **não estão embutidos no APK**. A presença de um runtime ou de uma biblioteca nativa não é, por si só, prova de que o Minecraft inicia.

## Validação

- Host: sh scripts/run-jdk8-self-tests.sh
- Host de runtime/segurança: scripts/test-runtime-preflight-host.sh, scripts/test-runtime-manifest-host.sh, scripts/test-runtime-package-metadata-host.sh, scripts/test-native-library-archive-extractor-host.sh e scripts/test-android-native-dependency-validator-host.sh
- Android: workflow de verificação compila Java e bibliotecas nativas ARM64 sem gerar APK. A validação em aparelho real ainda é necessária.
