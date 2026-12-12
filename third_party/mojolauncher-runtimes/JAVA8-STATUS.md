# Status do runtime Java 8 ARM64

## Pacote e procedência

- Fonte do workflow: asset oficial `jre8-pojav.zip` da release `rolling` do repositório `MojoLauncher/android-openjdk-build-multiarch`.
- Asset ID fixado: `666933890`.
- SHA-256 do ZIP original fixado no script: `a97cf40dc2eb1e642c3b5188260d7c42908a8f603556cc52492bf29d03eab6b3`.
- O workflow verifica esse SHA-256 antes de extrair os dois pacotes, combinar seus conteúdos e gerar o ZIP instalável pelo Nexus.
- Arquivos commitados em `java8/`: `java8-arm64-android.zip` (19.595.371 bytes), `java8-arm64-android.zip.sha256` e `java8-arm64-android.json`.
- SHA-256 do ZIP gerado: `7d1800252983856faf990ee99301cbdde46004b0450bf975dc75d1f2dcd6533d`.
- Commit de importação do pacote: `35e449fd33ca4b7eea3c1ad1b1380cae0837ab1a`.

## O que é validado automaticamente

- A origem oficial é limitada ao asset e SHA-256 fixados.
- O ZIP oficial contém `universal.tar.xz` e `bin-arm64.tar.xz`; os dois são extraídos com caminhos controlados.
- A união dos TAR.XZ valida conflitos, links relativos, limites de arquivos e caminhos fora da raiz.
- O resultado declara Java `1.8.0_512`, arquitetura `aarch64`, `bin/java`, `lib/rt.jar` ou `lib/rt.jar.pack`, `libjvm.so` e `libjli.so`.
- Cabeçalhos ELF dos binários centrais são conferidos como ELF64 AArch64.
- Testes host inspecionam o runtime real: `MojoRuntimePackageVerifierSelfTest` passou em 21 verificações, `Java8AndroidRuntimeInspectorSelfTest` em 26 e `Java8RuntimePackageSelfTest` em 7. Também cobrem metadados incorretos, arquivos ausentes, cabeçalhos ELF inválidos, links e entradas malformadas.

## Limites

- A procedência é validada pelo SHA-256 fixado do ZIP oficial completo; o verificador de assinatura RSA Mojo usado para Java 17/21/25 não é aplicado a Java 8.
- Os testes host não executam os binários ARM64.
- A validação estrutural não comprova carregamento no Android, dependências nativas completas, funcionamento do JLI no aparelho, renderização GL4ES/LWJGL ou inicialização do Minecraft.
- Não declarar o runtime como testado no dispositivo até instalar e executar `java -version` em um Android ARM64.
