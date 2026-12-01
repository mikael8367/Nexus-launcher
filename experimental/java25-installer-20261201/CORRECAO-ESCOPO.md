# Correção de escopo do pacote

O primeiro conjunto `patch-01.b64`–`patch-07.b64` foi publicado e preservado, mas contém também `app/src/test/java/br/com/nexuslauncher/game/runtime/RuntimeInstallPlanSelfTest.java`, fora da lista estrita de arquivos permitidos. Não use esse primeiro conjunto se o requisito for aplicar somente os caminhos listados.

Bundle corrigido e limitado: `patch-exato-01.b64`–`patch-exato-07.b64`. Base `origin/main`: `c5499e31e134b25e75098e5934742556613e52e7`. SHA-256 do patch descomprimido: `10f43739e6bb5029c914823176ef0a09e1498b57f7b254de0ff5ec7935811a62`; SHA-256 do gzip: `3703dd389ea9c33e435c7a7ae71e2f51706228306d2df782f384cfeb913f396c`. Os sete fragmentos concatenados, decodificados de Base64 e descompactados, formam o patch aplicável. `git apply --check` passou contra snapshot reduzido dos caminhos tocados, obtidos exatamente de `origin/main`.

O bundle corrigido contém 14 caminhos (fontes, três testes host especificados, scripts, fixture e documentos) e exclui o teste adicional do plano. O primeiro conjunto permanece intocado por segurança; este bundle corrigido é o recomendado. Limitações: experimental, não integrado, não Android/APK/release; testes host usam stubs; fontes/links upstream podem ser restritos; pouco espaço em disco; dois artefatos reais tiveram assinatura e arquitetura verificadas em streaming, sem salvar nem extrair os arquivos.
