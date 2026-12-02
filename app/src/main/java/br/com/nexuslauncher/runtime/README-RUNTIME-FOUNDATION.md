# Runtime Android ARM64: estado e próximos contratos

## O que existe neste diretório

`AndroidRuntimeInspector` é uma verificação local, somente leitura, em Java 8: exige Android API 23+, ABI ARM64, major Java declarado compatível (8/17/21), `libjvm` dentro do `JAVA_HOME` sem escapar dele por caminho/symlink, e cabeçalhos ELF64 little-endian AArch64 ET_DYN com versão válida para JVM, ponte JNI do app e dependências nativas informadas pelo instalador. Não baixa, executa, carrega ou apaga arquivos. Uma checagem positiva significa apenas que alguns cabeçalhos/arquivos existem; não prova versão, origem, completude, dependências dinâmicas, funcionamento, segurança ou compatibilidade com Minecraft. `AndroidRuntimeInspector.Inspection.launchStatus()` e `LaunchPlan.launchStatus()` permanecem invariavelmente `NOT_LAUNCHABLE_NO_VALIDATED_JNI_RUNTIME_ADAPTER`; preparar argumentos não inicia o jogo.

A classe é uma base de diagnóstico e não está ligada à interface, ao instalador nem ao botão Jogar. Não foi criada uma chamada falsa para `ProcessBuilder("java")`: um JRE desktop Linux usa ABI/loader Linux (glibc), não o ambiente Android/Bionic, e o Android restringe a execução de binários graváveis pelo app. Um runtime Android ARM64 precisa ser compilado/empacotado especificamente para Android e integrado por bibliotecas nativas; políticas modernas do Android também restringem execução/carregamento de código nativo gravável conforme a versão-alvo e o modo de empacotamento.

## Bloqueio para executar de verdade

O projeto não inclui JRE ARM64, `libjvm.so`, bridge nativa JNI, bibliotecas LWJGL/GLFW/OpenAL, renderer ou processo launcher. Sem o código nativo real, não existe um ponto de entrada honesto para iniciar HotSpot/Minecraft. `JNI_CreateJavaVM` não é uma API Java que o app possa chamar diretamente: requer código nativo, carregar a VM Android-specific, configurar `java.home`/classpath/propriedades/streams/sinais e resolver colisões entre símbolos/JNI do ART e da JVM embutida. Alternativamente, um launcher nativo Android pode executar um runtime Android corretamente empacotado em subprocesso; isso tampouco é `java` de desktop nem está pronto neste app. O padrão de processo vs JVM no processo precisa ser escolhido e validado com o projeto nativo concreto antes de se escrever uma interface de execução.

O código existente declara `minSdk 23` e Java de compilação 8. API 23 é apenas a versão mínima do app, não uma garantia de runtime OpenJDK compatível. Java 8/17/21 precisam vir em pacotes ARM64 construídos para Android; versões do Minecraft/mod loaders têm requisitos próprios, a ler dos metadados oficiais (o projeto tem `VersionRequirements`). Não reduzir requisito de versão para forçar compatibilidade.

## Fontes públicas verificadas

- [MojoLauncher (sucessor baseado em Pojav, código-fonte e instruções de build)](https://github.com/MojoLauncher/MojoLauncher): README declara launcher Minecraft Java Edition para Android e build `:app_mojo:assembleDebug`; informa LGPL-3.0. É referência atual para estudar integração real, não dependência já integrada. O README lista componentes terceiros com licenças distintas.
- [PojavLauncher, branch v3_openjdk (descontinuado; README aponta sucessor)](https://github.com/PojavLauncherTeam/PojavLauncher/blob/v3_openjdk/README.md): documenta OpenJDK mobile ARM64 8/17/21, OpenGL no ambiente OpenJDK e OpenAL, e dependências como GL4ES (MIT) e LWJGL3 (BSD-3). É evidência de viabilidade da abordagem, não de que os binários/código estejam neste launcher.
- [Pojav android-openjdk-build-multiarch](https://github.com/PojavLauncherTeam/android-openjdk-build-multiarch): scripts de build/empacotamento Android; sua documentação cita NDK r10e para uma receita antiga. Não copiar cegamente esse toolchain legado.
- [Pojav LWJGL3 Android](https://github.com/PojavLauncherTeam/lwjgl3): fork Android/iOS inclui adaptação `lwjglx` e instruções Android ARM64; repositório marcado arquivado, licença BSD-3. LWJGL desktop/Maven sem natives Android não substitui este fork.
- [Pojav GL4ES](https://github.com/PojavLauncherTeam/gl4es): tradução OpenGL 2.1/1.5 para GLES 2.0/1.1, MIT; o README registra limitações de shaders, framebuffers e outras extensões. Não é substituto geral para OpenGL moderno.

Licenças são heterogêneas (LGPL, GPL, BSD, MIT, zlib e de terceiros). Antes de redistribuir código ou binários, auditar a licença do componente/versão exata, notices, obrigações de fonte/relocação e compatibilidade entre licenças. Esta base não copia nem redistribui dependências.

## Roteiro necessário, antes de declarar execução

1. Escolher fonte upstream/versões suportadas e uma estratégia de atualização segura; auditar licenças e proveniência por artefato.
2. Implementar instalador transacional para conteúdo em diretório privado do app: manifesto de arquivos explícito, TLS + hashes publicados pela fonte confiável, validação de tamanho/ELF/ABI, extração contra path traversal e symlinks, cancelamento e recuperação sem apagar dados de usuário. O verificador atual não autentica arquivos.
3. Incluir/buildar uma bridge JNI ARM64 real e dependências compatíveis; decidir subprocesso Android ou VM no processo, resolver load order/sinais/símbolos, ciclos de vida da surface/input e isolamento de falhas. Carregar só bibliotecas do APK/área própria validada, nunca caminho arbitrário.
4. Integrar runtime ao launch arguments builder usando metadados oficiais e regras de classpath/assets/natives; não passar access tokens/client secrets em argumentos, ambiente ou logs. Passar credenciais por mecanismo seguro em memória e nunca registrar o plano sensível.
5. Integrar renderer e áudio (GL4ES ou alternativa avaliada); Zink exige Vulkan e não é intercambiável com GL4ES. GLFW desktop não cria por si só uma surface Android. Testar GPU/driver e versões/mod loaders individualmente.
6. Só então expor estado de execução na UI e validar em dispositivos reais. Nenhum APK foi gerado.

## Testes e limitações desta entrega

A checagem é executável em API Java 8 puro e não tem dependência Android adicional. Casos a testar no projeto: ELF AArch64 bom; arquivo curto/malformado e ELF x86/32-bit; JVM ausente; caminho absoluto/traversal/symlink fora de `JAVA_HOME`; bridge/dependência ausente; API <23; aparelho sem ABI; major divergente; e resultado positivo que ainda reporta `NOT_LAUNCHABLE_NO_VALIDATED_JNI_RUNTIME_ADAPTER`. Nesta revisão não foi possível compilar nem executar os testes: não há `javac`, Gradle nem Android SDK disponível, e o disco do ambiente está quase cheio. O APK e os binários grandes não foram baixados.


## Pacotes de runtime Android ARM64 (Java 8/17/21/25)

A branch `feature/java8-arm64-runtime-only` adiciona um workflow separado para preparar quatro pacotes MojoLauncher Android ARM64, sem misturá-los com o APK do launcher:

- Java 8: asset upstream `jre8-pojav.zip`, SHA-256 fixado no script.
- Java 17: asset upstream `jre17-pojav.zip`, SHA-256 fixado no script.
- Java 21: asset upstream `jre21-pojav.zip`, SHA-256 fixado no script.
- Java 25: asset upstream `jre25-pojav.zip`, SHA-256 fixado no script.

O script `scripts/prepare-java-arm64-runtimes.sh` valida o digest do ZIP upstream, seleciona apenas `universal.tar.xz` e `bin-arm64.tar.xz`, rejeita tipos de arquivo TAR não suportados e caminhos inseguros, verifica a versão/arquitetura declarada, inspeciona ELF64 AArch64 de `bin/java` e `libjvm.so`, e gera um ZIP individual, SHA-256 e JSON de metadados por versão. O workflow `Package Java 8 17 21 and 25 ARM64 Android runtimes` publica esses pacotes como artefatos separados do GitHub Actions.

Os quatro pacotes **não são embutidos no APK**: isso evita aumentar cada instalação do launcher com dezenas de megabytes de runtimes opcionais. O workflow de empacotamento não instala os runtimes no telefone, não cria uma tela de seleção, não registra autorização no `RuntimeRegistry` e não prova que a JVM pode ser carregada no Android. A integração de download/instalação no app ainda exige um fluxo que consuma os artefatos com hashes autenticados, extraia com segurança, registre o runtime e valide a execução real. O instalador e o catálogo aceitam os majors 8/17/21/25 estruturalmente; isso não significa que qualquer versão de Minecraft ou Forge funcione com todos eles.

A referência upstream é [MojoLauncher android-openjdk-build-multiarch](https://github.com/MojoLauncher/android-openjdk-build-multiarch/releases/tag/rolling). O rótulo `rolling` é mutável; os quatro digests dos assets estão fixados no script para impedir que uma substituição silenciosa seja aceita. Os digests não substituem a auditoria contínua de proveniência/licenças do projeto upstream.
