# Inicialização JVM/JLI no Android

## Fluxo integrado

O LaunchFlowController monta o LaunchPlan com a classe principal, classpath, argumentos da JVM e argumentos do Minecraft. Depois das verificações de runtime e dos nativos do jogo, ele entrega o plano ao AndroidJliLaunchOrchestrator, que inicia o serviço :jli_runtime em um processo Android separado da interface.

Dentro do serviço, a ordem é:

1. Montar caminhos de busca para as bibliotecas nativas do app e para os diretórios reconhecidos do runtime ARM64.
2. Atualizar o caminho do linker Bionic. Em Android API 24+, a implementação procura android_update_LD_LIBRARY_PATH e o alias __loader_android_update_LD_LIBRARY_PATH; se nenhum existir, falha sem continuar.
3. Conferir e carregar o libjvm.so selecionado, usando o mesmo descritor de arquivo que foi conferido por SHA-256. O carregamento é RTLD_NOW | RTLD_GLOBAL e exige que JNI_CreateJavaVM, JNI_GetDefaultJavaVMInitArgs e JNI_GetCreatedJavaVMs pertençam ao próprio arquivo verificado.
4. Conferir e carregar libjli.so pelo bridge nativo, exigindo que JLI_Launch pertença ao arquivo conferido.
5. Chamar JLI_Launch com o vetor completo do LaunchPlan. É o JLI que inicializa a JVM e executa a classe principal do Minecraft; o bridge não passa o JNIEnv* do ART para JNI_CreateJavaVM.

O serviço tem processo separado da UI, mas continua sendo um processo do próprio app gerenciado pelo Android/ART. Não é um UID isolado nem uma sandbox independente. Uma falha fatal/exit() do JLI pode encerrar o processo de jogo sem encerrar a Activity do launcher.

## Bloqueios que continuam ativos

A ligação entre LaunchFlowController e o serviço JLI está no código, mas o botão Jogar ainda não chega à chamada JLI enquanto AndroidNativeLaunchGate.requireReady() não passar. Esse gate continua fechado até existir preparação e prova de carga dos nativos Android ARM64 de LWJGL/GLFW e áudio. O extrator atual também só aceita ELF ARM64: os natives desktop x86/x86_64 do manifesto oficial de Minecraft não são substitutos para os binários Android.

Portanto, esta integração finaliza o caminho de carregamento JNI/JLI e prepara o início da VM, mas não é prova de que Minecraft 1.12.2 já abre ou renderiza neste dispositivo. Ainda é necessário integrar os natives Android compatíveis, executar um teste real em aparelho ARM64 e validar renderização, entrada e áudio. Não remover o gate para contornar essa falta.

## Segurança e limites

- Exige Android API 23+, dispositivo ARM64 e runtime Android Java 8, 17 ou 21. O caminho de lançamento atual não habilita Java 25.
- O runtime precisa estar no armazenamento privado do app e registrado/validado. O gate confere o manifesto, o fingerprint do pacote registrado, a localização de bin/java, libjvm.so, libjli.so e os argumentos.
- O SHA-256 da JVM é calculado no runtime registrado e revalidado no serviço usando o mesmo descritor de arquivo; isso vincula o carregamento ao arquivo selecionado, mas não substitui a verificação de proveniência do pacote original.
- dlopen executa construtores ELF e carrega dependências DT_NEEDED. A busca de caminhos ajuda o linker a encontrar as bibliotecas do runtime, mas não garante que todas as dependências sejam compatíveis com Bionic ou que não haja colisão de versões.
- O atualizador de LD_LIBRARY_PATH usado em Android API 24+ é uma API interna do linker, não uma API pública estável do SDK. A disponibilidade precisa ser confirmada nos aparelhos suportados; se não estiver presente, o fluxo falha fechado.
- O serviço aceita uma tentativa por processo. O timeout de 30 segundos cobre somente a conexão inicial; o jogo pode permanecer em execução por tempo indeterminado. A saída é capturada em log limitado e o retorno do JLI não é confundido com prova de renderização.

## Testes

scripts/test-jli-host.sh compila os bridges JNI/JLI no host, carrega um libjvm.so real do JDK de teste, verifica o descritor aberto, rejeita símbolos ausentes/ELF inválido e confere o caminho de bibliotecas. O mesmo script também inicia um processo nativo limpo, chama o JLI_Launch real do JDK 8 host e confirma que uma classe Java mínima executou.

O smoke test de JLI real comprova a sequência no Linux host, não o linker Bionic, o processo Android secundário, drivers ARM64 ou o jogo. A confirmação final exige build Android e teste em dispositivo real.
