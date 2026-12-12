# Runtimes Java ARM64 do MojoLauncher

**Estado dos arquivos no repositório:** os pares ARM64 de Java 17, 21 e 25 estão em `java17/`, `java21/` e `java25/`. Cada pasta contém `universal.tar.xz`, `bin-arm64.tar.xz` e o manifesto original `version`.

Os binários Java 17 e 21 já estavam no repositório e foram comparados com o ZIP recebido: ambos os pares são byte a byte idênticos. O par Java 25 foi importado para `main` pelo workflow `.github/workflows/import-mojo-java25-runtime.yml`.

## Java 25 — arquivos importados

Fonte fixada: [MojoLauncher/jre-download, commit faac2844d29d8d1419bf8bd9e291317641dbca47](https://github.com/MojoLauncher/jre-download/tree/faac2844d29d8d1419bf8bd9e291317641dbca47/components/jre-25).

- `universal.tar.xz` — 23.544.992 bytes; SHA-256 `b499d888d76a9c5d8fa16dad6515db3b3a706446c79d3bad5981f84cf09f3fab`.
- `bin-arm64.tar.xz` — 5.687.504 bytes; SHA-256 `d72f8a4a6d48b170ee26638aa3c31970518cbc2af809df1eed024c5882fb7e09`.
- `version` — cópia byte a byte do manifesto original já preservado neste diretório.

O workflow conferiu os dois SHA-256, validou o fingerprint DER do certificado, verificou as duas assinaturas RSA/SHA-256, testou a integridade XZ e conferiu os membros essenciais do TAR, incluindo `lib/modules`, `bin/java`, `lib/server/libjvm.so`, `lib/libjli.so`, `JAVA_VERSION=25` e `OS_ARCH=aarch64`. A execução terminou com sucesso e gravou somente os dois arquivos TAR.XZ Java 25.

## Instalação e compatibilidade

A presença dos arquivos não significa que estejam instalados no telefone nem que Minecraft tenha iniciado. `MojoVerifiedPairRuntimeInstaller` é experimental e não está conectado ao fluxo do launcher; nenhum pacote é executado durante a validação. São necessários testes em dispositivo Android ARM64 antes de declarar compatibilidade de JVM ou Minecraft.

Os pacotes Java 17/21/25 foram compilados pelo projeto MojoLauncher. Java 8 é tratado separadamente pelo Nexus Launcher e não está incluído neste conjunto.


## Java 8 ARM64

O Java 8 está distribuído como ZIP autocontido em `java8/java8-arm64-android.zip`, criado a partir do asset oficial `jre8-pojav.zip` da release MojoLauncher. O workflow conferiu o SHA-256 publicado do ZIP original antes de extrair e montar o runtime AArch64. O manifesto JSON registra asset ID, URL e SHA-256 de origem; o arquivo `.sha256` registra o ZIP autocontido produzido. O ZIP commitado tem 19.595.371 bytes e SHA-256 `7d1800252983856faf990ee99301cbdde46004b0450bf975dc75d1f2dcd6533d`.

A garantia de procedência usada aqui é o SHA-256 fixado do asset oficial completo. O verificador de assinatura RSA usado para Java 17/21/25 não é aplicado aos pacotes Java 8. A inspeção estrutural não comprova que a JVM carregue no Android nem que Minecraft inicialize; isso precisa ser testado em aparelho ARM64.
