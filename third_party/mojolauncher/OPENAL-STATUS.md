# OpenAL: integração Android em estágio experimental

## Implementado nesta branch

- OpenAL Soft 1.24.3 é baixado e compilado pelo CMake a partir do commit fixo
  `dc7d7054a5b4f3bec1dc23a42fd616a0847af948`.
- Backend OpenSL ES habilitado; Oboe desabilitado.
- `libopenal.so` é produzido como biblioteca nativa ARM64 junto ao app.
- `OpenALRuntime` tenta carregar a biblioteca antes da chamada experimental
  JLI e possui smoke test JNI que abre e fecha o dispositivo OpenAL padrão.
- Licenças do OpenAL Soft, PFFFT e fmt estão preservadas em
  `third_party/licenses/` e `app/src/main/assets/licenses/`.
- CI compila Java/C++ sem gerar APK e verifica ELF ARM64, símbolos OpenAL,
  presença da string do backend OpenSL ES e símbolo JNI do teste de dispositivo.

## Limites ainda não resolvidos

- O smoke test só abre e fecha o dispositivo; não reproduz áudio.
- O binding OpenAL do LWJGL ainda não foi ligado ao OpenAL Soft do aplicativo.
- Não foi testado áudio dentro do Minecraft em aparelho Android real.
- O fluxo JLI segue experimental, fail-closed e não está conectado ao botão Jogar.

Não declarar áudio do Minecraft funcional até que o binding LWJGL consiga criar
contexto, fonte e buffer e reproduza áudio em dispositivo Android real.
