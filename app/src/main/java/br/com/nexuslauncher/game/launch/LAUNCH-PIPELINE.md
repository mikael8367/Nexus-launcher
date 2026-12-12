# Pipeline completo de inicialização (vanilla primeiro)

Estado documentado em dezembro de 2026, branch feature/complete-launch-pipeline.
Este documento descreve a cadeia real de inicialização e seus limites honestos.

## Cadeia integrada (componentes existentes + adições estritamente incrementais)

1. Arquivos instalados: gameDirectory/versions/<id>/<id>.json, libraries/ e
   assets/ produzidos pelo VanillaInstaller; diretório natives/ preparado.
2. Runtime: seleção fornecida pelo instalador de runtimes (IA 1) via
   RuntimeSelectionSource; RuntimeRegistry.select() revalida a árvore e só
   aceita runtime registrado por instalação verificada nesta sessão.
3. Material de confiança: RuntimeManifestCapture gera o inventário (manifesto
   versão 1) da árvore verificada; o digest de libjli.so usa um valor fixado
   (pinned) quando existir ou é calculado da árvore verificada.
4. Plano: LaunchInvocationPreparer.prepare() valida artefatos e monta
   classpath, argumentos da JVM, argumentos do Minecraft, propriedades e
   identidade (perfil offline: usuário + UUID offline + token "0"/legacy).
5. Handoff: JliLaunchRequest.prepare() (one-shot, sem duplicação de classes)
   compõe o argv via LaunchPlanJliCoordinator.
6. Despacho: AndroidJliLaunchOrchestrator → AndroidJliLaunchService (processo
   isolado :jli_runtime), que repete todos os preflights (registro, ABI,
   manifesto, hash de libjli, caminhos canônicos, argv) e chama
   JliLaunchBridge.launch (JLI_Launch nativo).

## Adições desta branch (nada foi apagado ou reimplementado)

- LaunchFlowController: orquestrador completo do fluxo (etapas, cancelamento,
  diagnóstico final). Vanilla primeiro; mod loaders entram depois do vanilla.
- JliOutputCapture + captura no serviço: stdout/stderr do jogo (herdados do
  processo isolado) vão para jli-launch-output.log e para um anel em memória
  que alimenta o diagnóstico final.
- JliRuntimeTerminator + ProcessTable: encerramento real do processo
  :jli_runtime (a forma suportada de parar a JVM despachada).
- LaunchSingleFlight: impede inicializações duplicadas na UI (o serviço tem a
  própria trava por instância).
- LaunchDiagnostics: relatório final detalhado por etapa, com saída capturada,
  sem alegar jogo renderizado.
- Botão JOGAR: confirmação explícita de risco (exigência do handoff), diálogo
  de progresso por etapa, cancelamento e diagnóstico.

## O que NÃO está comprovado

## Bloqueios identificados na auditoria de integração

- **Extração nativa integrada; validação em aparelho pendente:** `LaunchFlowController`
  agora valida os JARs de classifier pelo SHA-1/tamanho do version JSON, exige
  ELF ARM64, extrai os `.so` para diretórios privados identificados por SHA-256
  e passa a lista real de arquivos ao `LaunchInvocationPreparer`. O caminho
  `java.library.path` inclui os diretórios-pai de cada biblioteca (não presume
  busca recursiva). Classificadores desktop x86/x86_64 são recusados.
- **Instalação de runtime não está ligada à interface:** a tela atual oferece
  varredura/diagnóstico local; não chama `RuntimeManager.installAsync`.
  A descoberta local não concede confiança persistente e o registro autoriza
  apenas runtimes instalados/verificados na sessão atual. Portanto, ainda não
  existe um caminho completo na interface para instalar, registrar e selecionar
  Java ARM64.
- **Ambiente gráfico não está ligado à JVM:** a branch gráfica confirma que
  ainda faltam GL4ES ARM64 empacotado, backend GLFW/LWJGL Android, áudio OpenAL
  real e encaminhamento de eventos de toque/teclado/gamepad.

Esses bloqueios são anteriores à validação em aparelho: o pipeline atual pode
preparar e despachar uma solicitação JLI em condições controladas, mas não
constitui ainda uma cadeia funcional que mostre Minecraft 1.12.2 na tela.

- Nada aqui comprova que o Minecraft renderiza: um código de retorno 0 prova
  o despacho no processo isolado, não um jogo visível. Renderização/entrada
  (IA 3) ainda não estão integradas.
- A execução real depende de um runtime verificado instalado nesta sessão;
  sem isso, o fluxo falha de forma controlada na etapa de runtime.
- Mod loaders (Forge, Fabric, Quilt) ainda não são despachados; a diferença
  entre eles exige ajustes no plano (classpath, argumentos e mainClass) que
  serão ligados ao ModLoaderPreparer em etapa própria, após o vanilla.
- Nada foi compilado ou executado neste ambiente: a validação é o CI de
  self-tests (host) + compilação Android + teste em dispositivo real.

## Testes

- Host (scripts/run-jdk8-self-tests.sh): LaunchSingleFlightSelfTest,
  ProcessTableSelfTest, OutputRingSelfTest, LaunchDiagnosticsSelfTest,
  RuntimeManifestCaptureSelfTest, JliOutputCaptureSelfTest (além dos existentes).
- Dispositivo: fluxo JOGAR com runtime verificado; falhas de despacho,
  cancelamento e encerramento exercitáveis pela UI.
