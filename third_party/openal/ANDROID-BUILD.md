# OpenAL Soft Android ARM64

O projeto compila OpenAL Soft 1.24.3 a partir do arquivo-fonte upstream fixado.
Não redistribui o AAR nem o binário do wrapper MojoLauncher auditado em
`REDISTRIBUTION-AUDIT.md`. O backend Oboe fica desabilitado.

## Compilação

Requisitos: Android NDK, CMake, Ninja, tar, sha256sum e llvm-readelf/readelf.
Defina `ANDROID_NDK_HOME` e execute:

```sh
scripts/build-openal-android-arm64.sh
```

O script confere SHA-256 da fonte, compila para Android API 23 / arm64-v8a,
exige o backend OpenSL ES, desabilita Oboe e backends desktop, valida ELF64
AArch64 e instala o resultado em
`app/src/main/jniLibs/arm64-v8a/libopenal.so`.

O binário gerado é artefato de build e não deve ser versionado automaticamente.

## Integração no jogo

`OpenALRuntime.load()` é o carregador explícito Android. Ele precisa ser
chamado somente depois que o processo do jogo e o caminho de bibliotecas
nativas estiverem preparados. Isso não conecta sozinho a API OpenAL do LWJGL
nem comprova reprodução de áudio. A resolução do binding LWJGL e o teste em
aparelho físico ainda são necessários.

## Licenças

OpenAL Soft é LGPL-2.0-or-later. Preserve fonte e avisos correspondentes.
PFFFT e fmt têm avisos próprios preservados no repositório. Oboe não é
dependência desta compilação. Este documento não é parecer jurídico.
