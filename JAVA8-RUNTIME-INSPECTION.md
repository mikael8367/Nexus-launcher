# Inspeção estrutural de candidatos Java 8 ARM64

## Proveniência: sem par Java 8 autenticado

O commit upstream fixado para os pacotes verificados, [`MojoLauncher/jre-download` `faac2844d29d8d1419bf8bd9e291317641dbca47`](https://github.com/MojoLauncher/jre-download/tree/faac2844d29d8d1419bf8bd9e291317641dbca47/components), lista somente `jre-21`, `jre-25` e `jre-new` em `components/`; não fornece um Java 8. A cópia local de `third_party/mojolauncher-runtimes/` contém manifests, certificado e pares assinados somente para Java 17 e 21. Não foi encontrado para Java 8 um `version`/manifesto estável associado a artefatos e pins de confiança independentes. O relato do issue [MojoLauncher/MojoLauncher #181](https://github.com/MojoLauncher/MojoLauncher/issues/181) cita um arquivo `java8/8-arm64.tar.xz` e a falta de `libjli.so`, mas é um relato de usuário, não é uma distribuição autenticada nem fixa hashes/certificado.

Por isso, `MojoRuntimePackageVerifier` conserva inalterados os pins e regras de Java 17/21 e `MojoVerifiedPairRuntimeInstaller` continua limitado ao par assinado Java 17/21. Este inspetor não é integrado ao instalador, ao registry ou ao fluxo de lançamento.

## O que o inspetor faz

`Java8AndroidRuntimeInspector.inspect(File)` é uma leitura estrutural de diretório já extraído, sem download, escrita, chmod, carregamento ou execução. Ele:

- analisa um arquivo OpenJDK-style `release` limitado a 8 KiB, rejeitando valores não ASCII, linhas inválidas e chaves duplicadas;
- exige `JAVA_VERSION` compatível com Java 8 (`1.8.0...`) e `OS_ARCH="aarch64"`;
- aceita tanto o diretório JRE direto quanto uma raiz de JDK com subdiretório `jre/`;
- exige `bin/java`, `lib/rt.jar` **ou** `lib/rt.jar.pack`, `libjvm.so` em um dos layouts ARM64 declarados no código e `libjli.so` em um caminho listado; rejeita arquivos requeridos que não sejam regulares/escapem da raiz;
- confere cabeçalho ELF64 little-endian AArch64, versão e tipo ELF apropriado (executável aceita `ET_EXEC`/`ET_DYN`; bibliotecas exigem `ET_DYN`) e limites da tabela de segmentos; não interpreta os segmentos nem `DT_NEEDED`.

O script oficial [Pojav `buildjre8/repackjre.sh`](https://github.com/TeamPojavLauncher/pojav-android-openjdk-build-multiarch/blob/buildjre8/repackjre.sh) confirma que `makeuni` transforma cada `*.jar` em `*.jar.pack` e apaga o `.jar`, mas também remove `bin/`, `release`, `lib/aarch64/` e `lib/jexec`; o alvo `makearch aarch64 arm64` separado inclui `release`, `bin/` e `lib/aarch64/`. Portanto, o inspetor aceita somente o layout já montado que reúna as peças apropriadas — não o tarball universal isolado. Isso demonstra coerência dos nomes/layouts com o script, não compatibilidade funcional nem proveniência de um artefato baixado. O conteúdo de `.jar.pack` não é descompactado ou validado.

Esses caminhos são um perfil estrutural, não uma alegação de que algum artefato Mojo Java 8 foi autenticado. As verificações usam APIs `java.io`/`java.util` disponíveis no nível mínimo API 23; o teste `Files.createSymbolicLink` é exclusivamente host. Cabeçalho e limites ELF não provam dependências, símbolos Bionic, linker ou API 23 — isso requer inspeção mais profunda e teste em aparelho ARM64. `java.io` não oferece aqui uma captura atômica no-follow: a árvore deve ser privada e permanecer inalterada durante a inspeção; um concorrente pode causar TOCTOU. Os fixtures são sintéticos e não confiáveis; o resultado expõe `authenticated=false` e `launchAuthorized=false`. Não foram executados runtime, JAR, APK nem código nativo.

## Teste host

```sh
bash scripts/test-java8-android-runtime-inspector-host.sh
```

O teste compila em modo de compatibilidade com Java 8, executa as verificações no JDK disponível e cria fixtures pequenos temporários; não baixa runtimes, archives, JARs ou APKs. A classe de produção usa apenas `java.io`, `java.util` e regexes da plataforma, evitando `java.nio.file` (API 26) para manter compatibilidade de compilação com `minSdk 23`. Isso não substitui um build Android nem teste em dispositivo.
