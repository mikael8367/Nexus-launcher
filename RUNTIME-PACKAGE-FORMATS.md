# Formatos de pacote de runtime

## Instalador ZIP existente

`VerifiedRuntimeInstaller` aceita um ZIP autocontido que contenha o layout esperado da JRE: `release`, `bin/java` e `lib/server/libjvm.so` com cabeçalho ELF AArch64. Ele confere o SHA-256 fornecido por uma fonte confiável, impõe limites e rejeita caminhos inseguros. Não interpreta arquivos TAR.XZ.

## Pacotes MojoLauncher divididos

Os pacotes MojoLauncher de Java 17, 21 e 25 são diferentes: cada runtime é dividido em:

- `universal.tar.xz`: arquivos compartilhados, incluindo `lib/modules`;
- `bin-arm64.tar.xz`: executáveis e bibliotecas ARM64, incluindo `bin/java`, `lib/server/libjvm.so` e `lib/libjli.so`;
- `version`: manifesto original com assinaturas destacadas RSA/SHA-256 dos arquivos TAR.XZ.

O `MojoRuntimePackageVerifier` compara o hash do manifesto com o valor fixado por versão, valida o certificado e a chave pública pelos fingerprints fixos e verifica as assinaturas dos dois arquivos. A lista e a ordem do manifesto são específicas: Java 17/21 têm cinco entradas; Java 25 tem quatro. Não se deve reutilizar a lista de nomes do manifesto de Java 17/21 para Java 25.

O `MojoVerifiedPairRuntimeInstaller` é uma transação experimental para arquivos já disponíveis localmente. Primeiro cria cópias privadas dos quatro arquivos, verifica as cópias exatas que serão extraídas e usa `MojoXzRuntimeStager` e `MojoTarRuntimeStager` com limites de memória, tamanho, quantidade de entradas e bytes expandidos. O TAR aceita somente arquivos comuns, diretórios e links simbólicos relativos de arquivo; rejeita traversal, caminhos absolutos, arquivos especiais, links rígidos, extensões TAR, colisões e destinos de link fora da pasta de staging. Links são adiados até ambos os TARs serem lidos e materializados como cópias regulares; referências futuras e cadeias são suportadas, mas ciclos, diretórios e destinos ausentes são rejeitados. A árvore final passa por validação de metadados e cabeçalhos ELF AArch64 antes de ser promovida por rename no mesmo diretório, sem sobrescrever IDs existentes.

## Limites atuais

- O instalador pareado é experimental, não baixa os arquivos e não está conectado ao `RuntimeManager`, à interface ou ao botão Jogar.
- O resultado do staging não significa que a runtime esteja autorizada a executar; o resultado do instalador mantém `launchable=false`.
- Validação de cabeçalhos ELF não comprova dependências completas, possibilidade de carregar a JVM no Android, áudio/gráficos ou início do Minecraft.
- Os testes host usam fixtures sintéticos para caminhos e transações; eles não substituem a instalação e execução em um aparelho Android ARM64.


## Runtime Java 8 ARM64

Java 8 usa o asset oficial `jre8-pojav.zip`, que agrupa `universal.tar.xz`, `bin-arm64.tar.xz` e um arquivo `version` com o commit de origem. O script `prepare-java-arm64-runtimes.sh` baixa o ZIP, verifica o SHA-256 publicado e fixado para o asset oficial, extrai e valida os dois TAR.XZ e gera `java8-arm64-android.zip` com o layout autocontido consumido por `VerifiedRuntimeInstaller`. O SHA-256 da saída e os metadados da origem acompanham o ZIP.

A confiança de origem usada pelo importador é o hash fixo do ZIP oficial completo; a assinatura RSA do manifesto Mojo não é validada no fluxo Java 8. A inspeção estrutural Java 8 é separada e deliberadamente não autoriza execução. Os testes host validam layout e rejeitam arquivos/ELFs inválidos, mas não carregam a JVM ARM64.
