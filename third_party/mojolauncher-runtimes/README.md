# Runtimes Java ARM64 do MojoLauncher

Pacotes oficiais do MojoLauncher para Android ARM64, preservados sem alteração para futura integração. Isto não conecta o botão Jogar nem comprova que o Minecraft funcione. Não executar ou instalar automaticamente.

Fonte dos arquivos: https://github.com/MojoLauncher/jre-download/tree/faac2844d29d8d1419bf8bd9e291317641dbca47/components
Certificado original: https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/assets/cert.pem
Código e infraestrutura de build: https://github.com/MojoLauncher/android-openjdk-build-17-25 e https://github.com/MojoLauncher/jre-download

Cada runtime exige tanto universal.tar.xz quanto bin-arm64.tar.xz. Os manifestos version contêm as assinaturas oficiais RSA/SHA-256; os quatro arquivos foram verificados com o certificado acima antes do envio. Os pacotes universal incluem avisos e licenças de cada módulo em legal/. Consulte as licenças e fontes upstream antes de redistribuir ou integrar. A presença destes arquivos não prova compatibilidade ou autoriza execução. Java 8 não consta nesta distribuição do Mojo.
