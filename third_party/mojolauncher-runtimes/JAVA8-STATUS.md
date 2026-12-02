# Status do runtime Java 8 ARM64

Estado em dezembro de 2026. Este documento registra o que existe e o que falta,
sem promessas.

## O que existe hoje

- Cadeia completa de instalação: VerifiedRuntimeInstaller (download HTTPS de ZIP
  OpenJDK-style ARM64 com SHA-256 fixado, extração segura, validação de layout
  release/bin/java/libjvm.so, chmod de executáveis, instalação atômica) e
  RuntimeManager.installAsync, que registra o runtime verificado na sessão via
  RuntimeRegistry.registerVerified — condição exigida para seleção e execução.
- Fluxo na interface (aba Runtimes): "Instalar runtime (URL + SHA-256)" e
  "Testar java -version (runtime verificado)" — despacha [bin/java, -version]
  pelo processo isolado :jli_runtime e mostra a saída capturada.
- Inspeção experimental de runtime Java 8 (Java8AndroidRuntimeInspector) e
  manifestos de dependência com preflight.

## O que NÃO existe

- Nenhum pacote Java 8 ARM64 publicado nas fontes confiáveis do projeto. A
  distribuição MojoLauncher preservada em third_party/mojolauncher-runtimes
  contém Java 17 e 21 (pares universal.tar.xz + bin-arm64.tar.xz, formato TAR.XZ,
  assinados com o certificado do MojoLauncher) e NÃO inclui Java 8.
- O instalador atual exige ZIP; os pacotes TAR.XZ preservados não são instaláveis
  por esse caminho (o staging TAR.XZ existe como componente separado, sem
  promoção para instalação registrada).

## Como provisionar um Java 8 ARM64 (sem inventar confiança)

1. Obter/buildar um OpenJDK 8 Android ARM64 (por exemplo a partir das
   infraestruturas de build documentadas do MojoLauncher) empacotado como ZIP
   contendo release, bin/java e lib/server/libjvm.so (ou layout equivalente).
2. Publicar em HTTPS e calcular o SHA-256 do arquivo; essa origem e o digest
   devem ser conferidos por quem instala (o campo da UI pede exatamente isso).
3. Instalar pela aba Runtimes informando URL, SHA-256, ID (ex.: java8-arm64),
   versão 8 e a raiz do runtime dentro do ZIP.
4. Validar com "Testar java -version": a saída deve mostrar
   openjdk/java version "1.8.x" capturada do processo isolado.

## Validação no dispositivo (o que comprova o quê)

- java -version com versão reportada comprova que a JVM 8 inicia neste
  dispositivo via JLI. Não comprova renderização de Minecraft 1.12.2.
- Para 1.12.2 (Java 8), o fluxo JOGAR reutiliza o mesmo pipeline: versão
  instalada, runtime selecionado/validado, plano de invocação e despacho.
  A renderização ainda depende da integração gráfica (GL4ES/LWJGL), fora do
  escopo desta etapa.
