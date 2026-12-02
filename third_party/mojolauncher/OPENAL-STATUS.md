# OpenAL: integração independente em andamento

O AAR e o binário do wrapper MojoLauncher continuam fora da redistribuição.
A auditoria em `third_party/openal/REDISTRIBUTION-AUDIT.md` identificou
incertezas de licença sobre o wrapper e a combinação OpenAL Soft/Oboe; este
projeto não copia nem utiliza esses artefatos.

## Implementação Nexus

- O projeto compila OpenAL Soft 1.24.3 do commit fixado `dc7d7054a5b4f3bec1dc23a42fd616a0847af948` (tag upstream `1.24.3`).
- Backend OpenSL ES habilitado e obrigatório.
- Backend Oboe desabilitado.
- O target CMake `OpenAL` é integrado ao build nativo Android para empacotar
  `libopenal.so` em ARM64 junto com o aplicativo.
- `scripts/build-openal-android-arm64.sh` também oferece build isolado
  reproduzível por tag para CI/diagnóstico e valida ELF64 AArch64.
- `LaunchInvocationPreparer` inclui o diretório de bibliotecas nativas do app
  em `java.library.path`, além dos natives da instância.
- `AndroidJliLaunchService` tenta carregar OpenAL no processo dedicado e
  registra aviso se a biblioteca não estiver disponível.

## Limitações ainda abertas

Carregar a biblioteca não prova que o binding OpenAL do LWJGL 2 resolve todos
os símbolos nem que o dispositivo reproduz áudio corretamente. Ainda é
necessário validar o carregamento pelo JVM HotSpot e reprodução em aparelho
Android físico. Não afirmar áudio funcional até esse teste.
