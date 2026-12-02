# Nexus Launcher

Launcher nativo para Android ARM64, em desenvolvimento, com foco em preparar e futuramente executar Minecraft Java Edition. O projeto ainda **não inicia o Minecraft**: a interface, os instaladores, os validadores de runtime e a ponte JNI estão em diferentes níveis de implementação e ainda precisam ser conectados e validados em conjunto.

> **Estado atual:** o botão **Jogar** permanece desativado. Nenhuma versão do Minecraft, mod loader ou runtime está declarada como funcional no dispositivo.

## Funcionalidades presentes

- Interface Android nativa em orientação paisagem, com navegação inferior e telas para início, versões, mod loaders, contas, mods e configurações.
- Catálogo de versões do Minecraft e consulta de metadados de loaders, incluindo Fabric, Quilt, Forge e NeoForge.
- Catálogo oficial dinâmico do Minecraft Java e instalador vanilla que reconhecem as categorias `release`, `snapshot`, `old_beta` e `old_alpha` do manifesto Mojang. O instalador baixa metadados, cliente, bibliotecas e assets quando publicados para a versão; versões antigas podem usar argumentos legados. Consulte `VERSION-COMPATIBILITY.md` para os limites reais.
- Perfis Offline locais. Também existem implementações experimentais de autenticação Microsoft por authorization code + PKCE e Ely.by; os fluxos ainda precisam de validação ponta a ponta e não estão ligados à execução do jogo.
- Ferramentas para consulta de mods e integração com fontes como CurseForge/Modrinth, sujeitas à configuração e validação das APIs.
- Componentes de diagnóstico e testes independentes para catálogo, downloads, metadados, integridade de arquivos, runtimes e preparação de argumentos.

## O que ainda impede iniciar o Minecraft

### Runtime Java Android ARM64

O projeto contém verificadores, inventário de dependências, pré-voos e componentes experimentais de preparação de pacotes. Os pacotes oficiais MojoLauncher Java 17 e Java 21 estão preservados em `third_party/mojolauncher-runtimes/`; sua presença no repositório não significa que estejam instalados ou registrados pelo launcher.

Há código para analisar e preparar pares TAR.XZ/TAR de runtime com limites de segurança. Esse staging não equivale a uma instalação autorizada: autenticação do pacote, promoção final, registro e integração com o fluxo de execução ainda precisam ser concluídos e testados em conjunto. A verificação de metadados Java 25 documentada em `JAVA25-RUNTIME-VERIFICATION.md` permanece experimental e não habilita instalação.

### Execução da JVM e Minecraft

- Existe uma base JNI/JLI e serviços de pré-voo, mas a ponte ainda não está habilitada como um caminho de lançamento completo e validado.
- `RuntimeRegistry.Entry.isLaunchable()` retorna `false` intencionalmente. Encontrar ou inspecionar arquivos de runtime não autoriza sua execução.
- `LaunchInvocationPreparer` prepara e valida argumentos e classpath; não inicia a JVM.
- O botão **Jogar** mostra que o lançamento ainda não está disponível e não tenta iniciar o jogo.

### Gráficos, áudio e entrada

O repositório inclui o binário GL4ES ARM64 e referências de código-fonte do MojoLauncher, GLFW e SDL. GL4ES ainda não está integrado a uma superfície de jogo funcional. As bibliotecas e adaptações Android necessárias para LWJGL, GLFW/SDL, OpenAL, entrada por toque/teclado/controle e ciclo de vida da janela ainda precisam ser integradas e validadas. Arquivos de referência ou bibliotecas presentes isoladamente não comprovam compatibilidade.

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

1. Concluir e testar o fluxo seguro de instalação e registro de um runtime Android ARM64.
2. Integrar uma estratégia JNI/JVM real, com isolamento de falhas e pré-voos obrigatórios.
3. Integrar renderer, bibliotecas gráficas, áudio, janela e entrada Android.
4. Conectar catálogo, versão instalada, loader, conta, runtime e plano de lançamento em um fluxo único.
5. Fazer testes de ponta a ponta em dispositivos reais, começando por uma combinação específica de Minecraft, Java e mod loader, antes de declarar suporte.

**Não há promessa de compatibilidade até que cada combinação seja efetivamente testada.**
