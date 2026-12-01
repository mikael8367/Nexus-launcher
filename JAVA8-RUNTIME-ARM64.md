# Java 8 Android ARM64 runtime

## Runtime selecionado

O launcher passa a preparar exclusivamente o runtime **OpenJDK 8 Mobile para Android AArch64/ARM64** nesta etapa.

- Projeto de build upstream: [MojoLauncher/android-openjdk-build-multiarch](https://github.com/MojoLauncher/android-openjdk-build-multiarch), branch `buildjre8`.
- Pacote upstream: [jre8-pojav.zip](https://github.com/MojoLauncher/android-openjdk-build-multiarch/releases/download/rolling/jre8-pojav.zip).
- ID do asset GitHub: `666933890`.
- Tamanho publicado pelo GitHub: 29.105.721 bytes.
- SHA-256 publicado pelo GitHub: `a97cf40dc2eb1e642c3b5188260d7c42908a8f603556cc52492bf29d03eab6b3`.

O endereço upstream usa a tag mutável `rolling`, por isso o script exige o SHA-256 fixado acima antes de aceitar o pacote. O script seleciona apenas `universal.tar.xz` e `bin-arm64.tar.xz`; os payloads ARM32, x86 e x86_64 não são copiados para o runtime do Nexus.

## Como é empacotado

`scripts/prepare-java8-arm64-runtime.sh`:

1. baixa o ZIP upstream e verifica o SHA-256 fixado;
2. seleciona apenas os dois payloads necessários para ARM64;
3. rejeita caminhos TAR inseguros, links, arquivos especiais, duplicatas e tamanhos acima dos limites;
4. combina os payloads em uma árvore de runtime;
5. confere Java 8, `OS_ARCH=aarch64`, `bin/java`, `rt.jar`/ `rt.jar.pack`, `libjvm.so` e `libjli.so` com cabeçalhos ELF64 AArch64;
6. gera `java8-arm64-runtime.zip`, SHA-256 e metadados de proveniência.

A tarefa Gradle `prepareJava8Arm64Runtime` adiciona esses arquivos aos assets do APK durante a mesclagem de assets. O workflow manual **Package Java 8 ARM64 Android runtime** valida o pacote e publica um artefato de Actions separado; ele não gera APK.

## Limites importantes

- O runtime é incluído como asset compactado. Esta etapa **não o extrai automaticamente**, não o registra no `RuntimeRegistry` e não habilita o botão Jogar.
- O instalador verificado agora reconhece o layout Java 8 ARM64 com `lib/aarch64/`, mas a instalação do asset embutido ainda precisa ser conectada ao ciclo de vida do launcher.
- A inspeção ELF confirma arquitetura e estrutura, não compatibilidade funcional com Bionic, API Android, JNI ou execução de Minecraft.
- Nenhum teste em aparelho foi realizado nesta etapa. Não declare Java 8 funcional até testar a instalação e executar `java -version` no Android.
- O pacote upstream é de terceiros. Preserve as atribuições e revise as licenças do OpenJDK e das bibliotecas incluídas antes de distribuir builds publicamente.

## Verificação

No GitHub, execute manualmente **Actions → Package Java 8 ARM64 Android runtime → Run workflow**. O artefato esperado chama-se `Nexus-Java8-Android-ARM64`.

O teste não inicia Minecraft e não gera APK.
