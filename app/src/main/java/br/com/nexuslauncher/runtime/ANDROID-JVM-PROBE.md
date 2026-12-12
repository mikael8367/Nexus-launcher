# Ponte JNI: validação e carregamento de `libjvm` no processo JLI

## O que foi implementado

`AndroidJvmLibraryProbe` é usada pelo serviço `:jli_runtime` para carregar **somente** o `libjvm.so` selecionado pelo gate e cujo SHA-256 confere com o digest recebido do processo principal. O digest precisa vir de uma fonte independente e confiável; comparar um arquivo com um hash calculado do próprio arquivo não autentica sua origem. O processo principal mantém o runtime em armazenamento privado do app e o serviço revalida o hash antes de carregar; o arquivo não deve ser alterado durante a inicialização. `dlopen` executa os construtores ELF, por isso essa validação de confiança é uma precondição de segurança, não uma recomendação opcional.

Depois da conferência do digest, a bridge usa `dlopen(RTLD_NOW | RTLD_LOCAL)` e verifica a presença dos símbolos `JNI_CreateJavaVM` e `JNI_GetDefaultJavaVMInitArgs`. No fluxo do launcher, a sessão fica retida no processo do serviço durante toda a chamada a `JLI_Launch`; não é fechada logo após o retorno porque o ciclo de vida da VM e de suas threads pertence ao JLI. Erros são códigos/mensagens genéricos: não se registram caminhos, argumentos, tokens nem `dlerror()`.

**A ponte não chama esses símbolos, não cria JVM, não chama `main`, não inicia threads e não está conectada ao botão Jogar.** O estado `JNI_SYMBOLS_PRESENT_NO_VM_CREATED_MAIN_NOT_CALLED` significa somente que o carregador conseguiu abrir a biblioteca e os dois nomes de símbolo existem. Não prova que a VM iniciaria, que é compatível com Bionic/Android, que suas dependências estão completas ou que Minecraft funciona.

Uso conceitual, fora da thread de UI:

```java
AndroidJvmLibraryProbe.ProbeSession probe =
        AndroidJvmLibraryProbe.loadValidatedLibrary(libJvm, sha256DeManifestoConfiavel);
try {
    // A sessão é só uma inspeção de ABI; não iniciar o jogo com esse resultado.
} finally {
    probe.close();
}
```

O código do chamador deve manter a origem do digest confiável, executar a operação em worker próprio e fechar a sessão explicitamente. A classe não adquire tokens nem os coloca em argumentos ou logs.

## Por que não inicializa HotSpot dentro do app

O processo Android já é iniciado com a VM ART. A especificação JNI Invocation limita a criação a uma VM por processo; tentar chamar `JNI_CreateJavaVM` de outro `libjvm` nesse mesmo processo seria uma segunda VM concorrendo com ART. Além disso, o projeto não selecionou uma distribuição Android/OpenJDK específica cuja integração e coexistência estejam comprovadas. Misturar `JavaVM*`/`JNIEnv*` de ART e HotSpot, símbolos, sinais, bibliotecas nativas, propriedades `java.home`, threads e encerramento sem essa base testada poderia corromper ou encerrar o processo do launcher. `JNIEnv*` recebido pela bridge pertence exclusivamente ao ART e nunca é usado como ambiente da VM inspecionada.

Por isso a entrega escolhe deliberadamente o subconjunto verificável: carregamento pós-validação de hash e inspeção de símbolos; nenhuma tentativa de inicializar segunda VM. Uma arquitetura futura terá que escolher e validar uma VM Android-specific em outro processo ou uma integração explicitamente compatível com ART, incluindo lifecycle/threads e teste em dispositivo. Mesmo se uma chamada `main` algum dia retornar, isso não equivalerá a encerramento do processo: threads não-daemon e a VM podem continuar ativos. Esta implementação não relata retorno de `main` nem finalização de processo porque não os executa.

## Build e validação

O CMake do app compila só a bridge nativa `arm64-v8a`; a configuração ABI existente do Gradle permanece. O teste Java de gate usa arquivo temporário e testa hash válido/inválido/nome incorreto. Um smoke test opcional aceita caminho de um `libjvm.so` local confiável para exercitar `dlopen`, resolução dos símbolos e fechamento, mas não cria JVM nem roda Minecraft. A validação host não comprova compatibilidade Android/Bionic. Nenhum runtime foi baixado; nenhum APK foi montado; a UI, o botão Jogar e `AndroidRuntimeInspector` não foram alterados.
