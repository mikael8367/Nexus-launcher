# Verificação experimental do runtime Mojo Java 25

O código e testes do verificador estão preservados como patch na [branch experimental](https://github.com/mikael8367/Nexus-launcher/tree/experimental/instalacao-inicial-20261201/experimental/java25-20261201), não aplicados na main nem conectados ao launcher. A main contém esta documentação e o manifesto de teste. O verificador experimental é **read-only**: não baixa, extrai, instala ou executa runtime/JAR/ELF, e não habilita instalação. Ele aceita apenas o manifesto fixado e o certificado oficial fixado por fingerprints. Com um pacote fornecido futuramente pelo chamador, pode comparar sua assinatura RSA/SHA-256 com a assinatura destacada no manifesto; não extrai nem instala o pacote.

## Fontes upstream fixadas

As URLs usam commits imutáveis, não o branch móvel `master`/`v3_openjdk`:

- Manifesto original `components/jre-25/version`, MojoLauncher/jre-download commit [`faac2844d29d8d1419bf8bd9e291317641dbca47`](https://github.com/MojoLauncher/jre-download/blob/faac2844d29d8d1419bf8bd9e291317641dbca47/components/jre-25/version). O arquivo contém exatamente quatro linhas, nesta ordem: `universal.tar.xz`, `bin-arm64.tar.xz`, `bin-x86_64.tar.xz`, `bin-arm.tar.xz`; cada assinatura Base64 decodifica para 512 bytes (RSA-4096).
- O fixture local `third_party/mojolauncher-runtimes/java25/version` é uma cópia byte a byte desse arquivo, 2.807 bytes, SHA-256 `43a93bebe9f9e9edd7c12cd7650deabdbc002e5bf63d65eaa56e95d0b4fe0df3`.
- Certificado `app_mojo/src/main/assets/cert.pem`, MojoLauncher/MojoLauncher commit [`510e12ee6825c77f6db61b8d3025841ef7b6c1e9`](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/assets/cert.pem). Usa o fixture público já existente `third_party/mojolauncher-runtimes/cert.pem`; o SHA-256 do PEM é `ebbeafa5003bace9a21fda2b26d4267c832749caaec5edc5ef31df8cc3915278`, do DER certificado `1898586e410b91ff6697d344eb371ece02c556df2c8b4a8713f66affc0ec6f1b` e da chave SubjectPublicKeyInfo `c376fb3a63dafecc24dbed737a2ab7457a5f81cf1d158798b55c0f2b824babfd`.
- O formato e o método de assinatura são conferíveis no [`assemble.sh`](https://github.com/MojoLauncher/jre-download/blob/faac2844d29d8d1419bf8bd9e291317641dbca47/assemble.sh) e no [`SignatureCheckUtil.java`](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/java/git/artdeell/mojo/utils/SignatureCheckUtil.java). O script oficial assina cada `.tar.xz` com `openssl dgst -sha256 -sign`; o verificador oficial usa `SHA256withRSA` no conteúdo do stream. O arquivo `version` é um pacote de assinaturas `nome:base64`.

A chave e certificado são confiáveis neste código somente pela igualdade exata de fingerprints, não por validade temporal do certificado. A fonte do manifesto e a do certificado são repositórios diferentes sob MojoLauncher; isso não substitui revisão/auditoria independente do upstream.

## Comportamento e salvaguardas

- `MojoJava25RuntimeVerifier.verifyMetadata(...)` limita as entradas a 8 KiB/16 KiB, compara o hash exato do manifesto, impõe ASCII/LF, nomes e ordem fixos, Base64 canônico e assinatura de 512 bytes, e valida o certificado único RSA-4096 por fingerprint DER e SPKI.
- `verifyPackage(...)` aceita somente `universal.tar.xz` e `bin-arm64.tar.xz`, consome o stream incrementalmente sob limites de 64 MiB/16 MiB, verifica a assinatura completa RSA/SHA-256 e devolve SHA-256 e bytes lidos. Os limites são cotas de segurança com margem, não tamanhos ou hashes atribuídos aos artefatos; sem os binários não foi possível confirmar que comportam os pacotes upstream reais.
- Não há hash SHA-256 publicado/pinado para os bytes dos pacotes Java 25 neste trabalho: não foram baixados. A assinatura do manifesto é a prova de integridade do conteúdo quando um pacote é efetivamente fornecido e a assinatura passa. Não declarar um pacote verificado apenas por validar manifesto/certificado.
- `verifyPackage(...)` atesta somente a sequência de bytes lida naquele stream e não bloqueia nem vincula um caminho/arquivo. Se outro fluxo vier a preparar instalação, deverá gravar e verificar os mesmos bytes em arquivo temporário privado e promover apenas esse arquivo após sucesso; não deve verificar um caminho mutável e reabri-lo depois (risco TOCTOU). Esta classe não faz staging nem extração.
- A verificação não inspeciona estrutura TAR/XZ, caminhos, links simbólicos, permissões, dependências ELF, ABI/API Android, espaço em disco ou possibilidade de execução. `verified` não significa `installable`; ambos os resultados mantêm `installable=false`.
- O código não é chamado por `RuntimeManager`, `RuntimeRegistry`, `LauncherActivity` ou fluxo de instalação. Nada é registrado como runtime disponível.

## Compatibilidade e testes

- Código de produção Java puro compatível com Java 8 e Android minSdk 23; não adiciona dependências. `java.util.Base64` não é usado no código de produção (decoder estrito próprio para API 23).
- Script host isolado: `scripts/test-java25-mojo-runtime-verifier-host.sh`; compila somente os dois arquivos Java 25 com `-source 1.8 -target 1.8` e executa o self-test. Exige `JAVA_HOME` apontando para JDK 8.
- O self-test valida os fixtures reais de manifesto/certificado; exercita diretamente rejeições de ordem/duplicação de nomes, Base64 inválido, CRLF e certificado duplicado; e cobre limites, leitura curta/zero, truncamento e overflow de limite. Um fixture RSA sintético em memória prova assinatura e rejeição de payload adulterado no mesmo primitivo de stream. Ele não substitui a verificação do pacote oficial.
- Como os binários Java 25 foram deliberadamente não baixados, não foi possível comprovar a assinatura de um artefato real, comparar SHA-256 de pacote nem testar staging/extração/execução. Essa lacuna bloqueia integração/instalação operacional.
