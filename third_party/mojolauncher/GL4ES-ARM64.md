# GL4ES ARM64 do MojoLauncher

O arquivo `app/src/main/jniLibs/arm64-v8a/libgl4es_114.so` é uma cópia idêntica do binário presente em `app_mojo/src/main/jniLibs/arm64-v8a/libgl4es_114.so` do pacote MojoLauncher `MojoLauncher-3_openjdk.zip`. A licença MIT fornecida pelo pacote está em `third_party/licenses/GL4ES-MIT.txt`. GL4ES é atribuído aos autores indicados nesse aviso; origem do projeto: https://github.com/ptitSeb/gl4es.

Inspeção estática: ELF64 AArch64, biblioteca compartilhada para Android, dependências declaradas em liblog, libc, libm e libdl. Isso não comprova funcionamento no Android nem identifica todas as bibliotecas carregadas dinamicamente. O arquivo está no diretório convencional do Android Gradle Plugin, mas não houve build de Android nem teste do empacotamento. O renderer não foi conectado ao jogo.
