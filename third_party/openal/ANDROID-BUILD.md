# OpenAL Soft Android ARM64

O projeto compila OpenAL Soft 1.24.3 diretamente da tag upstream `1.24.3` (commit `dc7d7054a5b4f3bec1dc23a42fd616a0847af948`).
Não redistribui o AAR nem o binário do wrapper MojoLauncher auditado em
`REDISTRIBUTION-AUDIT.md`. O backend Oboe fica desabilitado; OpenSL ES é
exigido pelo CMake. O backend OpenSL carrega `libOpenSLES.so` dinamicamente,
portanto essa biblioteca do Android não precisa aparecer como `DT_NEEDED`.

## Compilação

Requisitos: Android NDK, CMake, Ninja e Git. Defina `ANDROID_NDK_HOME` e
execute:

```sh
bash scripts/build-openal-android-arm64.sh
```

O script clona a tag `1.24.3` e verifica o commit imutável
`dc7d7054a5b4f3bec1dc23a42fd616a0847af948`, compila para Android API 23 / `arm64-v8a`, exige o backend
OpenSL ES, desabilita Oboe e ferramentas/exemplos de desktop, valida ELF64
AArch64 e instala o resultado em
`build/openal-arm64/libopenal.so` (saída isolada; não entra no source set do APK).

O binário gerado é artefato de build e não deve ser versionado automaticamente.
A workflow `Build OpenAL Android ARM64` publica o binário como artefato do
GitHub Actions para inspeção; ela não gera APK. O target CMake do aplicativo
usa a mesma tag e inclui `libopenal.so` no diretório nativo do app durante o
build Android normal.

Os avisos LGPL, PFFFT/BSD e fmt/MIT ficam em `third_party/licenses/` e são
copiados para `app/src/main/assets/licenses/` para acompanhar a distribuição.

## Integração no jogo

`OpenALRuntime.load()` é o carregador explícito Android. Ele precisa ser
chamado somente depois que o processo do jogo e o caminho de bibliotecas
nativas estiverem preparados. Isso não conecta sozinho a API OpenAL do LWJGL
nem comprova reprodução de áudio. A resolução do binding LWJGL e o teste de
reprodução em aparelho físico ainda são necessários.

## Licenças

OpenAL Soft distribui o texto LGPL versão 2 em `COPYING`. Preserve fonte e avisos correspondentes
quando distribuir a biblioteca. PFFFT e fmt têm avisos próprios preservados
no repositório. Oboe não é dependência desta compilação. Este documento não
é parecer jurídico.
