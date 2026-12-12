# JNI, carregamento de libjvm e caminho do linker Android

## O que a bridge faz

AndroidJvmLibraryProbe é chamada pelo serviço :jli_runtime, não pelo processo principal da interface. Ela valida o caminho canônico e o SHA-256 de libjvm.so, mantém aberto o mesmo descritor de arquivo que foi conferido e entrega esse descritor ao código nativo. O código nativo usa android_dlopen_ext no Android (ou /proc/self/fd nos testes host), com RTLD_NOW | RTLD_GLOBAL, e confirma que três símbolos pertencem ao arquivo conferido: JNI_CreateJavaVM, JNI_GetDefaultJavaVMInitArgs e JNI_GetCreatedJavaVMs.

A sessão nativa fica retida no processo do serviço durante a chamada JLI. A bridge de inspeção não chama diretamente JNI_CreateJavaVM e não usa o JNIEnv* fornecido pelo ART como ambiente da VM HotSpot. Em seguida, JliLaunchBridge abre libjli.so verificado e chama JLI_Launch com os argumentos produzidos pelo LaunchPlan. A inicialização da VM e a execução da classe principal ficam sob responsabilidade do JLI.

## Caminho de bibliotecas nativas

AndroidRuntimeLibraryPath inclui somente diretórios existentes e conhecidos dentro de JAVA_HOME (layouts ARM64 modernos e legados) e o diretório nativo do app. Recusa links simbólicos e diretórios fora de JAVA_HOME. Antes de carregar a JVM, o serviço configura LD_LIBRARY_PATH; no Android API 24+, a implementação procura a rotina de atualização do linker Bionic usada por launchers Android. Se a rotina interna não estiver disponível, a inicialização é recusada em vez de continuar com um caminho possivelmente incompleto.

Esse caminho de busca não prova que todas as bibliotecas DT_NEEDED existem, têm a ABI correta ou são compatíveis com Bionic. O carregamento efetivo é feito com RTLD_NOW, de modo que dependências não resolvidas devem falhar antes do handoff para JLI_Launch. Conflitos entre bibliotecas, pré-carregamento de dependências especiais do OpenJDK e peculiaridades do linker de cada fabricante ainda precisam ser validados nos dispositivos suportados.

## Limites

O processo :jli_runtime é separado do processo da Activity, porém ambos pertencem ao mesmo aplicativo e usam o modelo de processos Android. Isso isola um exit() fatal da interface principal, mas não cria um UID isolado. A criação efetiva da HotSpot ocorre pelo JLI dentro desse processo, depois que o launcher verifica e carrega libjvm.so; a presença dos símbolos de invocação, sozinha, não prova que a JVM completará sua inicialização.

A conexão do fluxo está implementada, mas AndroidNativeLaunchGate continua bloqueando o envio do plano até que LWJGL/GLFW/áudio Android ARM64 estejam preparados e carregados. Nenhum teste host comprova que Minecraft 1.12.2 renderiza ou inicia no Galaxy A12. A validação em aparelho real continua pendente.

## Testes

scripts/test-jli-host.sh exercita o carregamento de libjvm.so real do JDK host, o vínculo ao descritor verificado, a validação dos três símbolos JNI, o caminho de busca e as rejeições para símbolos ausentes/ELF inválido. Em outro processo nativo, também chama o JLI_Launch real do JDK 8 host e confirma a execução de uma classe Java mínima. Isso comprova o fluxo no Linux host, não o carregamento Android/Bionic.
