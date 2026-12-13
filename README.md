# Nexus Launcher

Launcher Android para Minecraft: Java Edition, com foco inicial em Android ARM64 (arm64-v8a) e execução em modo paisagem.

> **Estado atual:** a base do launcher, os fluxos de instalação e a infraestrutura experimental de runtime/JNI/renderização estão no repositório. A inicialização completa do Minecraft e a renderização real no dispositivo ainda **não estão comprovadas**. O projeto mantém verificações de segurança que bloqueiam o início quando os componentes nativos exigidos não estão prontos.

## Estado do projeto

| Área | Situação no código |
|---|---|
| Aplicativo Android | Projeto Gradle configurado; applicationId br.com.nexuslauncher, versão 0.1.2, Android mínimo 6.0 (API 23) |
| Arquitetura | Build do app filtrado para ARM64 (arm64-v8a) |
| Interface | Activities de bootstrap, configuração inicial e launcher; orientação paisagem |
| Catálogo e instalação Vanilla | Código para consultar o manifesto oficial e baixar metadados, cliente, bibliotecas e assets |
| Contas | Implementações para perfil offline, Microsoft (OAuth/PKCE) e Ely.by presentes no código |
| Mod loaders | Preparadores/instaladores e componentes de catálogo para loaders presentes; compatibilidade real varia por versão |
| Gerenciamento de runtimes | Registro, inspeção, instalação verificada, seleção e recibos de runtimes implementados |
| Java ARM64 | Pacotes de Java 8, 17, 21 e 25 estão versionados em third_party/mojolauncher-runtimes/; isso não significa que estejam embutidos no APK |
| JLI/JVM | Serviço Android isolado e ponte JNI/JLI implementados; execução real depende de runtime válido e das verificações de integridade |
| GLFW Android / MojoExec | Integração de preparação da superfície e callbacks presente; não equivale a comprovar uma sessão Minecraft renderizada |
| GL4ES / EGL / renderizadores | Seletor com Holy GL4ES, MobileGlues e Zink (Mesa/Kopper) empacotados e conectados ao backend GLFW via `MojoExec.prepareEgl`; LTW não se aplica ao pipeline LWJGL2 atual. Renderização completa do Minecraft ainda não validada em dispositivo |
| LWJGL ARM64 | Workflow e script de compilação para gerar pacote ARM64; o artefato precisa ser produzido e integrado ao pacote de execução |
| OpenAL | Build nativo configurado com OpenAL Soft/OpenSL ES e teste de abertura do dispositivo; áudio do Minecraft ainda depende da integração LWJGL |
| Entrada por toque/teclado | Classes de ponte de entrada, fila de eventos e overlay presentes; validação ponta a ponta no jogo pendente |
| APK | Workflow manual para gerar APK debug como artefato do GitHub Actions; não cria uma Release automaticamente |

## O que já existe

- Aplicativo Android com entrada em paisagem.
- Catálogo e instalador de arquivos da versão Vanilla, com downloads HTTPS, limites de tamanho e validação de integridade.
- Estrutura de contas offline, Microsoft e Ely.by.
- Componentes para preparação de versões e mod loaders.
- Gerenciador de runtimes com registro, seleção e instalação verificada.
- Fluxo de inicialização com captura de logs, diagnóstico, cancelamento e execução JLI em processo Android separado.
- Verificações para arquitetura, bibliotecas nativas, GLFW/GL4ES e OpenAL.
- Código de integração baseado em componentes do MojoLauncher, mantidos em third_party/mojolauncher/.
- Workflows para compilar o APK, gerar bibliotecas LWJGL ARM64 e empacotar runtimes Java.

## Bloqueios e trabalho pendente

1. **Fechar a integração dos binários nativos:** garantir que os arquivos corretos de LWJGL, GLFW/MojoExec, GL4ES, OpenAL e dependências estejam disponíveis no diretório nativo esperado no dispositivo.
2. **Validar a JVM no Android real:** confirmar carregamento de libjli.so e libjvm.so, ABI, dependências ELF, argumentos e encerramento controlado para cada runtime suportado.
3. **Concluir a cadeia Minecraft → LWJGL → GLFW → EGL (GL4ES/MobileGlues/Zink):** a preparação da superfície e os probes não provam que o Minecraft consiga criar a janela, o contexto gráfico e desenhar os frames.
4. **Validar áudio e controles dentro do jogo:** o teste do dispositivo OpenAL não comprova reprodução pelo binding LWJGL; os eventos de toque/teclado precisam ser testados ponta a ponta.
5. **Executar testes em dispositivo ARM64:** instalação limpa, download de versão, seleção de Java, inicialização, troca de superfície, rotação/configurações, logs, encerramento e recuperação de falhas.
6. **Confirmar compatibilidade por versão:** Forge, Fabric, OptiFine e outras combinações exigem testes individuais; a presença de instaladores não significa suporte universal.

### Por que o botão Jogar pode continuar bloqueado?

O fluxo de inicialização usa uma validação fail-closed. O launcher não deve iniciar a JVM quando faltam bibliotecas, quando elas não podem ser carregadas pelo Android ou quando as verificações de runtime/nativos não passam. Isso evita tratar metadados ou arquivos existentes como prova de que o jogo está pronto.

Um retorno bem-sucedido do despacho JLI, isoladamente, também **não prova** que o Minecraft abriu ou renderizou corretamente.

## Estrutura relevante

- app/src/main/java/br/com/nexuslauncher/ — código Android, interface, contas, instalação, runtime, inicialização e gráficos.
- app/src/main/cpp/ — pontes JNI e probes nativos; configuração CMake também compila componentes nativos.
- app/src/main/jniLibs/arm64-v8a/ — bibliotecas nativas pré-empacotadas no app.
- third_party/mojolauncher/ — fontes e componentes de integração MojoLauncher.
- third_party/mojolauncher-runtimes/ — arquivos de runtime Java ARM64.
- scripts/ — scripts de preparação e compilação.
- .github/workflows/ — automações de validação e geração de artefatos.

## Compilação

O projeto usa Gradle e Android Gradle Plugin. O workflow **Build Android APK (artifact only)** pode ser executado manualmente em GitHub → Actions → Build Android APK (artifact only) → Run workflow.

O workflow gera um APK debug e publica o arquivo como artefato temporário do Actions. Ele não cria uma Release e não é executado automaticamente em todo push.

Para compilar localmente em um ambiente com Android SDK, NDK e JDK compatíveis, execute:

    ./gradlew :app:assembleDebug

O build nativo usa CMake 3.22.1. Consulte os arquivos Gradle e os workflows para as versões exatas de SDK/NDK usadas na automação.

## Plataforma e escopo atual

- Sistema: Android.
- ABI alvo do aplicativo: ARM64.
- Orientação: paisagem.
- Versão mínima declarada: Android 6.0 (API 23).
- Minecraft: o instalador Vanilla é implementado; a inicialização completa ainda está em integração/validação.
- Java: pacotes 8, 17, 21 e 25 estão presentes no repositório, mas a compatibilidade e a execução devem ser verificadas por runtime e versão do Minecraft.

## Aviso de desenvolvimento

Este projeto está em desenvolvimento. Não considere o launcher pronto para jogar apenas porque o APK compila, porque um runtime foi extraído ou porque uma biblioteca passou em um probe isolado. O critério de conclusão é iniciar uma versão suportada do Minecraft em um dispositivo Android ARM64, manter a renderização e os controles funcionais e encerrar sem falhas ou perda de dados.
