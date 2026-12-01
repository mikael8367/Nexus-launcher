# Runtimes Java ARM64 do MojoLauncher

**Estado da publicação:** os dois pacotes do Java 17 estão neste repositório em java17/. Para o Java 21, apenas o manifesto está em java21/; o envio dos binários ainda não foi concluído.

Os arquivos de Java 17 e 21 foram baixados e suas assinaturas RSA/SHA-256 verificadas usando o certificado oficial do MojoLauncher. Os objetos Git dos arquivos Java 17 publicados correspondem aos arquivos de origem.

Fonte oficial dos pacotes (commit fixado): https://github.com/MojoLauncher/jre-download/tree/faac2844d29d8d1419bf8bd9e291317641dbca47/components

Java 17: https://github.com/MojoLauncher/jre-download/tree/faac2844d29d8d1419bf8bd9e291317641dbca47/components/jre-new

Java 21: https://github.com/MojoLauncher/jre-download/tree/faac2844d29d8d1419bf8bd9e291317641dbca47/components/jre-21

Cada runtime ARM64 precisa de universal.tar.xz e bin-arm64.tar.xz. Os pacotes universal incluem avisos e licenças em legal/. Código e infraestrutura de build: https://github.com/MojoLauncher/android-openjdk-build-17-25 e https://github.com/MojoLauncher/jre-download. Certificado original: https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/assets/cert.pem.

Não há integração ao botão Jogar e não foi demonstrado funcionamento no Android. Java 8 não consta nessa distribuição do MojoLauncher.