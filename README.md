# Nexus Launcher

Launcher nativo para Android ARM64, em desenvolvimento, que prepara Minecraft Java Edition (catálogo, downloads verificados, instalação de runtimes Java ARM64) e possui um pipeline experimental de inicialização até `JLI_Launch`. A renderização do jogo em dispositivo real **ainda não foi validada**: despacho concluído não comprova jogo visível.

> **Estado atual:** o botão **Jogar** inicia o fluxo experimental vanilla somente após consentimentos explícitos e com um runtime verificado restaurado nesta sessão. Nenhuma versão do Minecraft, mod loader ou runtime está declarada como funcional no dispositivo.

## Funcionalidades presentes

- Interface Android nativa em orientação paisagem, com navegação inferior e telas para início, versões, mod loaders, contas, mods e configurações.
- Catálogo de versões do Minecraft e consulta de metadados de loaders, incluindo Fabric, Quilt, Forge e NeoForge.
- Catálogo oficial dinâmico do Minecraft Java e instalador vanilla que reconhecem as categorias `release`, `snapshot`, `old_beta` e `old_alpha` do manifesto Mojang. O instalador baixa metadados, cliente, bibliotecas e assets quando publicados para a versão; versões antigas podem usar argumentos legados. Consulte `VERSION-COMPATIBILITY.md` para os limites reais.
- Perfis Offline locais. Também existem implementações experimentais de autenticação Microsoft por authorization code + PKCE e Ely.by; os fluxos ainda precisam de validação ponta a ponta e não estão ligados à execução do jogo.
- Ferramentas para consulta de mods e integração com fontes como CurseForge/Modrinth, sujeitas à configuração e validação das APIs.
- Componentes de diagnóstico e testes independentes para catálogo, downloads, metadados, integridade de arquivos, runtimes e preparação de argumentos.
- Compatibilidade experimental de instalação para LWJGL 2 no Minecraft legado: o instalador aplica a substituição Android ARM64 do MojoLauncher para as coordenadas suportadas de LWJGL 2. O JSON oficial permanece intacto; um overlay local separado aponta para os JARs e o classificador nativo ARM64 verificados por tamanho e SHA-1.

## O que ainda impede iniciar o Minecraft

### Runtime Java Android ARM64

Os pares oficiais MojoLauncher ARM64 de Java 17, Java 21 e Java 25 estão preservados em `third_party/mojolauncher-runtimes/java17/`, `java21/` e `java25/`. Cada runtime usa dois arquivos: `universal.tar.xz` e `bin-arm64.tar.xz`, além do manifesto de assinaturas `version`. Os pares Java 17 e 21 já existentes eram byte a byte iguais aos recebidos no ZIP; os dois binários Java 25 foram importados para `mobile-version` depois de conferir SHA-256, assinatura RSA/SHA-256 com o certificado MojoLauncher fixado, integridade XZ e estrutura ARM64.

O verificador `MojoRuntimePackageVerifier` aceita os manifestos fixados de Java 17, 21 e 25. O instalador experimental `MojoVerifiedPairRuntimeInstaller` também aceita as três versões e usa staging TAR.XZ/TAR limitado, caminhos confinados, rejeição de arquivos especiais, resolução adiada de links simbólicos como cópias regulares, validação do layout e promoção por rename no mesmo diretório. Os testes cobrem referências futuras, cadeias, ciclos, links ausentes e colisões.

**Limites importantes:** esse instalador experimental de pares recebe os quatro arquivos já disponíveis localmente; não faz download nem está ligado ao `RuntimeManager`, à interface ou ao botão Jogar, e seu resultado permanece `launchable=false`. O caminho ativo de instalação é o `PinnedPojavRuntimeInstaller` via `RuntimeManager` (ver `RUNTIME-INSTALLER.md`), com recibo autenticado pelo Android Keystore. A existência dos pacotes e a validação de cabeçalhos ELF não comprovam que a JVM carregue no Android; a execução/renderização real ainda exige teste em dispositivo ARM64.

O pacote Java 8 não faz parte destes arquivos Mojo Java 17/21/25; o projeto mantém um fluxo separado para Java 8.

### Execução da JVM e Minecraft

- Existe uma base JNI/JLI e serviços de pré-voo conectados num pipeline (`LaunchFlowController` → serviço isolado `:jli_runtime` → `JLI_Launch`), mas esse caminho ainda **não foi validado em dispositivo real**.
- `RuntimeRegistry.Entry.isLaunchable()` retorna `false` intencionalmente. Encontrar ou inspecionar arquivos de runtime não autoriza sua execução.
- `LaunchInvocationPreparer` prepara e valida argumentos e classpath; quem despacha é o serviço isolado, após pré-voos repetidos (registro, manifesto, SHA-256 de `libjli.so`, ELF, ABI).
- O botão **Jogar** exige perfil offline, versão instalada, runtime verificado nesta sessão, Surface Android válida e dois consentimentos explícitos; falhas de qualquer gate encerram o fluxo antes do `JLI_Launch`.

### Gráficos, áudio e entrada

O repositório inclui GL4ES ARM64 e o CMake busca GLFW Android, MojoExec e o código-fonte LWJGL2-GLFW em revisões fixadas. O CMake agora compila o JNI nativo `liblwjgl64.so` para Minecraft 1.12.2 e usa o `libjawt.so` ARM64 do mesmo upstream. Também compila os shims AWT headless do MojoLauncher (`libawt_headless.so` e `libawt_xawt.so`), que são stubs sem interface gráfica. A inicialização nativa do GLFW foi adiada até que os callbacks Android estejam instalados. Ainda falta validar a ligação JVM/JLI + LWJGL em execução, confirmar que as bibliotecas são carregadas pelo HotSpot, e testar renderização, áudio e entrada em dispositivo. A presença dos componentes e a compilação não comprovam que o Minecraft renderize.

## Uso do MojoLauncher

O MojoLauncher é uma referência técnica importante para a arquitetura Android/JVM e para os formatos de runtime. O código-fonte de referência preservado em `third_party/mojolauncher/` está fixado a uma revisão upstream e **não constitui uma integração completa**. A adaptação identificada em `THIRD_PARTY_NOTICES.md` é limitada; o subconjunto JNI copiado é apenas referência e não deve ser tratado como pronto para compilar ou executar.

Antes de reutilizar, modificar ou distribuir componentes de terceiros, consulte `THIRD_PARTY_NOTICES.md`, os arquivos de licença e a licença da versão exata de cada componente. Preserve avisos, atribuições e obrigações aplicáveis. Não remova os avisos de licença dos componentes upstream.

## Compilar e validar

Requisitos e versões estão detalhados em [BUILDING.md](BUILDING.md):

- JDK 17 para o Android Gradle Plugin.
- Android SDK API 35.
- Gradle Wrapper 8.9.
- NDK e CMake 3.22.1 para compilar a ponte nativa.
- ABI Android empacotada: `arm64-v8a`; `minSdk 23`.

Para compilar somente as fontes Java, sem gerar APK:

```sh
sh ./gradlew --no-daemon :app:compileDebugJavaWithJavac
```

Para executar os testes independentes disponíveis com JDK 8:

```sh
sh scripts/run-jdk8-self-tests.sh
```

Os workflows do GitHub Actions têm finalidades distintas:

- **Validation:** executa os testes independentes em push, pull request ou acionamento manual.
- **Verificar código Android:** compila as fontes Java quando acionado manualmente; não gera APK.
- **Build Android debug APK:** só é executado manualmente em Actions e gera um artefato Debug. Este README não executa esse workflow.

A compilação ou aprovação de testes host não substitui testes em Android real. Não há, neste momento, declaração de que o launcher tenha iniciado Minecraft em um dispositivo.

## Documentação técnica

- [BUILDING.md](BUILDING.md) — requisitos e validação de compilação.
- [VERSION-COMPATIBILITY.md](VERSION-COMPATIBILITY.md) — categorias de versões, requisitos Java e limites dos mod loaders.
- [RUNTIME-INSTALLER.md](RUNTIME-INSTALLER.md) — estado do instalador de runtimes.
- [RUNTIME-PACKAGE-FORMATS.md](RUNTIME-PACKAGE-FORMATS.md) — formatos e limitações dos pacotes.
- [JAVA8-RUNTIME-INSPECTION.md](JAVA8-RUNTIME-INSPECTION.md) — inspeção experimental de runtime Java 8.
- [JAVA25-RUNTIME-VERIFICATION.md](JAVA25-RUNTIME-VERIFICATION.md) — verificação experimental de metadados Java 25.
- [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) — atribuições e licenças de terceiros.

## Próximas etapas

1. Testar em dispositivo real o fluxo de instalação/registro de runtime (Pojav pinado + recibo Keystore), hoje validado apenas em host/CI.
2. Validar em dispositivo a estratégia JNI/JVM do pipeline experimental, com isolamento de falhas e pré-voos obrigatórios.
3. Validar renderer, bibliotecas gráficas, áudio, janela e entrada Android no mesmo teste de dispositivo.
4. Conectar loader e conta (Microsoft/Ely.by) ao plano de lançamento; hoje o despacho é vanilla + perfil offline.
5. Fazer testes de ponta a ponta em dispositivos reais, começando por uma combinação específica (Minecraft 1.12.2 + Java 8), antes de declarar suporte.

**Não há promessa de compatibilidade até que cada combinação seja efetivamente testada.**
