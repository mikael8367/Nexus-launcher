# Instalador experimental dos pares Mojo Java 17/21/25 ARM64

`MojoVerifiedPairRuntimeInstaller` é uma transação de arquivos para pares TAR.XZ do MojoLauncher já disponíveis localmente. Suporta Java 17, 21 e 25. Não baixa os arquivos, carrega JVM, inicia Minecraft, configura permissões executáveis, registra uma runtime para seleção ou altera a interface.

## Verificação e staging

- Recebe o manifesto upstream original, certificado obtido independentemente e os dois arquivos TAR.XZ.
- Copia os quatro arquivos para uma pasta temporária privada e verifica as cópias exatas que serão usadas.
- Confere hashes fixados do manifesto e dos arquivos, fingerprint do certificado DER e da chave pública e assinaturas destacadas RSA/SHA-256.
- Usa XZ com limite de memória e TAR USTAR com limites de bytes, entradas, tamanho por arquivo e expansão total.
- Aceita somente arquivos comuns, diretórios e links simbólicos relativos para arquivos. Rejeita traversal, caminhos absolutos, links rígidos, arquivos especiais, extensões TAR, duplicatas e colisões.
- Links simbólicos são adiados até os dois arquivos TAR terminarem de ser lidos. Depois são materializados como cópias regulares, permitindo referências futuras e cadeias sem criar links simbólicos reais. Ciclos, diretórios e destinos ausentes são rejeitados.
- Valida `release`, `lib/modules` e cabeçalhos ELF AArch64 de `bin/java`, `lib/server/libjvm.so` e `lib/libjli.so`.
- Promove a árvore por rename no mesmo diretório. IDs fixos `mojo-java-17-arm64`, `mojo-java-21-arm64` e `mojo-java-25-arm64`; um ID existente nunca é substituído.

A validação ELF confere cabeçalhos, não dependências completas nem possibilidade de carregar a JVM no Android. `InstallResult.launchable` permanece permanentemente `false`.

## Integração

A classe não está conectada a `RuntimeManager`, `RuntimeRegistry`, interface ou botão Jogar. O chamador teria de obter os arquivos localmente, escolher raiz interna privada segura e realizar a integração explícita com o sistema de recibos/registro. Não usar armazenamento compartilhado como raiz confiável.

## Testes

`scripts/test-mojo-verified-pair-installer-host.sh` compila com JDK 8 e usa `org.tukaani:xz:1.12` já disponível localmente (variável `XZ_JAR` pode apontar para o JAR). Fixtures host são sintéticas; não executam JVM, ELFs ou Minecraft. Testes em Android ARM64 continuam obrigatórios.
