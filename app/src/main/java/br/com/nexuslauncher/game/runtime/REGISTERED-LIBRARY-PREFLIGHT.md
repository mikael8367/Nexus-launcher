# Pré-voo estático pós-registro para libjli/libjvm

`RegisteredRuntimeLibraryPreflight` conecta as instalações existentes ao registro em `RuntimeRegistry` sem editar a interface ou o código de instalação. As APIs são síncronas e devem rodar em uma thread de trabalho.

Com o fluxo existente `RuntimeManager.installAsync`, a instalação já chega registrada; após receber a `Entry` de sucesso, encaminhe a inspeção para um worker (não execute varredura de arquivos no executor da UI):

```java
RegisteredRuntimeLibraryPreflight.Report preflight =
        RegisteredRuntimeLibraryPreflight.inspect(runtimeManager.registry(), entry.id, entry.javaMajor);
if (!preflight.artifactsValidated) {
    // Tratar como bloqueio; não entregar os caminhos a um loader.
}
```

Para um chamador que invoca diretamente `VerifiedRuntimeInstaller.installHttps` e ainda tem o `InstallResult`, `registerAndInspect(registry, installResult)` faz o registro e o pré-voo em sequência. Não chame esse método para uma instalação que `RuntimeManager` já registrou. As APIs passam por `RuntimeRegistry.select`, que recusa descoberta sem registro verificado nesta sessão e refaz a validação da árvore/digest de instalação antes de continuar.

O pré-voo encontra exatamente um `libjvm.so` em um destes layouts: `lib/server/libjvm.so` (JDK moderno), `lib/aarch64/server/libjvm.so` (Pojav/ARM64) ou `jre/lib/aarch64/server/libjvm.so` (JRE legado). Também encontra exatamente um `libjli.so` em qualquer subpasta de `JAVA_HOME`. Recusa caminhos fora do diretório privado do runtime, links simbólicos, múltiplos candidatos, tabelas ELF truncadas, tipo diferente de ET_DYN, ELF que não seja 64-bit little-endian AArch64, e cabeçalhos/tabelas de segmentos inconsistentes. A varredura tem limites de profundidade e quantidade de entradas. Arquivos inspecionados não são carregados nem executados.

Um `artifactsValidated=true` confirma somente essas verificações locais e o registro verificado nesta sessão. O SHA-256 do arquivo de instalação continua confiável apenas se a chamada original do instalador recebeu o digest de uma fonte autenticada e independente; este pré-voo não autentica fornecedor, manifesto, chaves ou dependências. Não verifica símbolos JNI, `DT_NEEDED`, construtores ELF, Bionic, permissões de execução em um aparelho, nem inicialização HotSpot/ART. **Não cria JVM, não chama `main`, não habilita o botão Jogar e não prova compatibilidade com Android ou Minecraft.** A sessão/registro não é revertida nem arquivos são apagados se o pré-voo falhar.

## Teste sem Android SDK

O teste standalone `RegisteredRuntimeLibraryPreflightSelfTest` usa arquivos ELF sintéticos e cobre registro seguido de pré-voo positivo, descoberta sem autorização, libjli ausente/ambíguo, ELF truncado, arquitetura errada e alteração após registro. Pode ser compilado com JDK 8 e um stub `android.os.Build` mínimo, junto com `RuntimeRegistry`, `VerifiedRuntimeInstaller`, o pré-voo e o teste. Não baixa binários e não carrega código nativo.
