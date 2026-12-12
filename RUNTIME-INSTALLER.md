# Instalador de runtime Java — estado e limites

O `VerifiedRuntimeInstaller` é um instalador ZIP autocontido. Ele espera um ZIP cujo diretório-raiz contenha `release`, `bin/java` e `lib/server/libjvm.so` com cabeçalhos ELF AArch64. O chamador deve fornecer URL HTTPS e SHA-256 confiável. A execução ocorre em uma thread de trabalho, com limites de arquivo, proteção contra traversal, staging privado e proteção para não sobrescrever IDs existentes.

## Pacotes MojoLauncher divididos

Os pacotes Java 17, 21 e 25 armazenados em `third_party/mojolauncher-runtimes/` são pares TAR.XZ, não ZIP autocontidos. Há um verificador e uma transação experimental separados:

- `MojoRuntimePackageVerifier`: compara os manifestos e digests fixados e verifica assinaturas RSA/SHA-256 com certificado e chave pública ancorados por fingerprints.
- `MojoXzRuntimeStager` e `MojoTarRuntimeStager`: fazem decodificação e extração com limites, caminhos confinados e tratamento seguro de links simbólicos como cópias de arquivos.
- `MojoVerifiedPairRuntimeInstaller`: valida e promove a árvore extraída sem sobrescrever IDs existentes.

Esse caminho experimental recebe os quatro arquivos já presentes no dispositivo; não realiza downloads. Ele ainda não está conectado a `RuntimeManager`, `RuntimeRegistry`, tela de runtimes ou botão Jogar e mantém `launchable=false`.

## Testes e compatibilidade

Os testes host usam JDK 8 para verificar os parsers, assinaturas sintéticas, cotas, caminhos, links, transações e falhas. Eles não executam uma JVM ARM64 real. Um teste aprovado em computador/CI não comprova que o runtime seja carregável no Android; instalação e execução em aparelho ARM64 ainda são necessárias.
