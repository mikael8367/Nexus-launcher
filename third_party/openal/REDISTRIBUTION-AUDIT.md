# OpenAL Soft / Mojo AAR — redistribuição: auditoria e decisão

**Status: bloqueado para redistribuição pública por ora.** A identidade do AAR e do `.so` ARM64 está confirmada, e as fontes/licenças dos submódulos estão preservadas; ainda não há base suficiente para declarar a combinação exata legalmente pronta para redistribuir. Este documento registra fatos verificáveis, não é parecer jurídico.

## Proveniência do artefato exato

- Repositório: <https://github.com/MojoLauncher/alsoft-android-aar>
- Commit solicitado e confirmado como HEAD remoto consultado: `f369161d5f9c05be976216bf76fc6886bc226135`; árvore Git `4e47019f217c8e26e92cc72dcb4ff931d6a673ea`. O commit está sem assinatura verificada pelo GitHub.
- `.gitmodules` aponta somente para `kcat/openal-soft` e `google/oboe`; os gitlinks fixam, respectivamente, `dc7d7054a5b4f3bec1dc23a42fd616a0847af948` (release OpenAL Soft 1.24.3) e `b15f5e39c01a7ada306d959e5129620b145fb8b4` (Oboe). A árvore do wrapper não contém patch/diff vendorizado nem cópia adicional do código-fonte; não encontrei LICENSE, COPYING, NOTICE ou arquivo equivalente próprio do wrapper em nenhuma entrada da árvore desse commit. Isso confirma ausência no snapshot, não uma licença implícita.
- AAR JitPack `https://jitpack.io/com/github/MojoLauncher/alsoft-android-aar/f369161d5f/alsoft-android-aar-f369161d5f.aar`: 3.084.378 bytes, SHA-256 `5a871ddecaf88f5a7c7c42047f12c1a25e2b37502fde81f6cf3ca34628de811e`. O conteúdo foi baixado apenas em memória para validação, não guardado como cópia adicional.
- O membro `jni/arm64-v8a/libopenal.so` tem 1.735.032 bytes e SHA-256 `8e379d6e331637f4c4e3538867ee32ad312fe24438645dce8d830011c7137cbb`; é byte a byte idêntico a `libopenal-arm64-v8a.so` local. Os outros membros nativos no AAR são `armeabi-v7a` (1.192.012 bytes), `x86` (1.899.916 bytes) e `x86_64` (1.805.280 bytes); nenhum deles foi copiado para cá.
- O binário é ELF64 AArch64, Android API 21, NDK r27 conforme metadados ELF. Isso identifica o artefato, mas não prova que o ambiente ou as opções de compilação foram completamente fixados/reproduzidos.

## Receita e fontes correspondentes

O `lib/build.gradle` do commit do wrapper configura CMake sobre o submódulo OpenAL Soft com Oboe e OpenSL ES habilitados e obrigatórios (`ALSOFT_BACKEND_OBOE=ON`, `ALSOFT_REQUIRE_OBOE=ON`, `ALSOFT_BACKEND_OPENSL=ON`, `ALSOFT_REQUIRE_OPENSL=ON`), Oboe vindo do submódulo local; desabilita PipeWire, PulseAudio, ALSA, OSS, Solaris, SndIO, JACK, SDL2, SDL3 e WAVE, e passa `CMAKE_C_FLAGS=-O3`. Declara `minSdk 21`, AGP 8.11.1 e Gradle 8.13. O script não fixa explicitamente versão do NDK nem do CMake. Não há patch local do wrapper a aplicar aos gitlinks. `DT_NEEDED` do `.so` não contém `liboboe.so`; Oboe não aparece como dependência dinâmica separada, o que é consistente com sua incorporação estática na biblioteca final.

As fontes completas dos dois gitlinks estão preservadas nestes arquivos, com hashes para conferir integridade:

- `openal-soft-1.24.3-source.tar.gz` — 1.249.213 bytes; SHA-256 `304fadc32dfee8f7cf2e08636e4fa940b9f27f8df205fcd352c792105bd8c345`.
- `OpenAL-Oboe-b15f5e39-source.tar.gz` — 6.279.900 bytes; SHA-256 `bc605cc0cee75126ab22443a4b4eb3d2b69d0bdc3caf07450659a11798fcb4a1`.

Validei os arquivos tar locais contra downloads das árvores-fonte exatas do GitHub: OpenAL Soft, 414/414 arquivos idênticos; Oboe, 1.161/1.161 idênticos; nenhuma falta, sobra ou diferença de conteúdo. O AAR contém os quatro `.so` por ABI, manifesto, metadados AAR e `classes.jar` vazio (22 bytes), mas não contém as fontes nem evidência de build reproduzível. O vínculo do artefato ao commit é confirmado pelo endereço/versão JitPack e metadados; não há atestado de build que prove bit a bit que esses commits e o ambiente declarados geraram o AAR.

As fontes OpenAL Soft incluem os componentes vendorizados pertinentes: PFFFT modificado (aviso `LICENSE-pffft`) e fmt 11.1.1 (MIT). A implementação `alc/backends/oboe.cpp/.h` está no OpenAL Soft; o código-fonte Oboe e seu `LICENSE` Apache-2.0 estão no segundo arquivo. Os quatro avisos locais foram comparados byte a byte às licenças dentro dos arquivos-fonte: `third_party/licenses/OpenAL-Soft-LGPL-2.0.txt`, `OpenAL-Soft-PFFFT-BSD.txt`, `OpenAL-Soft-fmt-MIT.txt` e `OpenAL-Oboe-Apache-2.0.txt`.

## Por que o bloqueio permanece

1. **Wrapper sem licença própria no commit auditado.** Não redistribuir o repositório/código/receita Mojo como se fosse permissivamente licenciado. O script Gradle identifica como o binário foi montado, mas sua árvore sem licença não concede, por si só, permissão para republicar esses arquivos. Não foi incluída cópia do wrapper neste diretório.
2. **Conjunto OpenAL Soft LGPL-2.0 + Oboe Apache-2.0.** A configuração exige Oboe e o binário final não o separa por dependência dinâmica. As licenças dos componentes individuais foram identificadas, mas a compatibilidade e as obrigações de distribuição da combinação exata precisam de revisão jurídica antes de declarar esse `.so` redistribuível. Não presumir que a licença Apache do Oboe substitua ou resolva a LGPL do OpenAL Soft.
3. **Fonte correspondente LGPL não é só o código do upstream.** A LGPL requer fornecer a fonte correspondente e os scripts necessários para controlar compilação/instalação, além dos avisos, licença e direitos aplicáveis de substituição/relinkagem/reverse engineering. Os dois tarballs comprovam os submódulos, mas não entregam uma cópia licenciada do wrapper/receita Gradle completa nem fixam todo o toolchain. Não anunciar os tarballs sozinhos como pacote de conformidade/reconstrução integral do AAR.

**Decisão operacional:** não publicar nem entregar o AAR/`.so` como binário redistribuível até que (a) o titular esclareça/licencie a receita do wrapper, (b) seja disponibilizada a fonte correspondente completa e as instruções/scripts de build aplicáveis, e (c) a combinação LGPL/Apache seja revisada. Alternativa técnica a avaliar separadamente: produzir outro build ARM64 de OpenAL Soft sem backend Oboe, com receita própria e dependências revisadas; esse seria outro artefato, não o `.so` do Mojo auditado aqui.

## Escopo desta etapa

A auditoria acima consistiu em inspeção de árvore Git/API, metadados/bytes do AAR, hashes, arquivos de licença, conteúdo dos arquivos-fonte, ELF e dependências. Nenhum `.so`, JAR, runtime baixado, app ou jogo foi executado; nenhum APK foi criado. Nenhum material do wrapper upstream sem licença própria foi copiado.

Um verificador Java experimental foi adicionado separadamente e testado em host. Ele não participa do lançamento nem empacota ou carrega a biblioteca. Para executar os testes de host é necessário Java 8 em `HOST_JAVA_HOME`, `JAVA_HOME` ou no PATH, além dos sete artefatos e avisos identificados pelo verificador. Os artefatos OpenAL locais não acompanham esta publicação enquanto a revisão de redistribuição estiver pendente, portanto o teste falha de maneira esperada em uma cópia sem esses arquivos. A verificação é estrutural, não é uma autorização de execução nem comprova funcionamento ou segurança no Android; os diretórios ancestrais não são abertos atomicamente, então não é uma fronteira de segurança contra alterações concorrentes.


## Atualização da integração independente (branch `feature/audio-controls-integration`)

A auditoria acima é o registro histórico da investigação do AAR MojoLauncher.
No estado atual desta branch, os tarballs de OpenAL/Oboe e o binário pré-compilado
citados na seção histórica **não estão versionados**. Foram adicionados os
avisos upstream LGPL, PFFFT/BSD e fmt/MIT em `third_party/licenses/` e cópias
para `app/src/main/assets/licenses/`.

A implementação atual não consome o AAR MojoLauncher nem Oboe. O build baixa a
tag upstream OpenAL Soft `1.24.3`, compila ARM64 com OpenSL ES obrigatório e
Oboe desabilitado, tanto pelo target CMake do app quanto pelo script isolado.
A tag é fixada no CMake e verificada pelo script. Isso constitui uma receita
independente do wrapper MojoLauncher, não uma reprodução do AAR auditado.

O verificador Java legado deste diretório ainda espera o binário e os tarballs
do AAR antigo; ele não é a verificação do novo build e não deve ser interpretado
como teste de prontidão da integração independente. A validação atual é feita
pelas workflows de compilação ARM64 e pelo build CMake Android. Antes de
redistribuir o APK, mantenha os avisos incluídos e revise as obrigações LGPL
aplicáveis à distribuição do binário e ao mecanismo de substituição/relinkagem.
