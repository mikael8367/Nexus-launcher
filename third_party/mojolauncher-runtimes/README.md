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
