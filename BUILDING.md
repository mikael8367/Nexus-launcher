# Validação local (sem APK)

## Requisitos

- JDK 17 (necessário ao Android Gradle Plugin 8.7.3).
- Android SDK com Android API 35 e licenças aceitas.
- Android NDK e CMake 3.22.1, necessários apenas para compilar a ponte nativa de inspeção JNI; a ABI empacotada permanece `arm64-v8a`.
- O Gradle 8.9 é baixado pelo Wrapper oficial na primeira execução; a distribuição binária tem SHA-256 fixado em `gradle/wrapper/gradle-wrapper.properties`.

O Wrapper JAR é o artefato oficial da versão 8.9. Seu SHA-256 foi conferido contra a referência oficial de checksums do Gradle: `498495120a03b9a6ab5d155f5de3c8f0d986a449153702fb80fc80e134484f17`.

## Conferir/compilar apenas o Java

Linux/macOS:

```sh
sh ./gradlew --no-daemon :app:compileDebugJavaWithJavac
```

Windows:

```bat
gradlew.bat --no-daemon :app:compileDebugJavaWithJavac
```

Esse alvo compila as fontes Java da variante Debug; ele não é uma tarefa de montagem, empacotamento ou publicação do aplicativo e não deve gerar APK. A validação automatizada usa somente esse alvo. Nenhum APK é criado por este conjunto de arquivos.

## Versões fixadas

- Android Gradle Plugin: 8.7.3 (já definido em `build.gradle`).
- Gradle Wrapper/distribuição: 8.9 (`-bin`).
- SHA-256 oficial de `gradle-8.9-bin.zip`: `d725d707bfabd4dfdc958c624003b3c80accc03f7037b5122c4b1d0ef15cecab`.
- Referência oficial dos checksums: <https://gradle.org/release-checksums/>.
