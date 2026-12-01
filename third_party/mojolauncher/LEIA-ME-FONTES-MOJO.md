# Fontes de referência do MojoLauncher para o Nexus Launcher

Estes arquivos são cópias de **fontes de referência**, não uma integração funcional nem um aplicativo pronto para executar Minecraft. Eles não são compilados pelo Nexus, não alteram sua interface e não conectam o botão Jogar. Cada pacote conserva os caminhos originais no respectivo repositório.

| Pacote | Repositório upstream | Commit fixado | Licença principal |
| --- | --- | --- | --- |
| `MojoLauncher-source-510e12ee6825.zip` | https://github.com/MojoLauncher/MojoLauncher | `510e12ee6825c77f6db61b8d3025841ef7b6c1e9` | LGPL-3.0 |
| `glfw-source-7a6c6ceb51f2.zip` | https://github.com/MojoLauncher/glfw | `7a6c6ceb51f20cd0db84dec2914ac1a0237051f6` | zlib |
| `mojoexec-source-9ec4b836e939.zip` | https://github.com/MojoLauncher/mojoexec | `9ec4b836e93900135bad823eaac16ebc81cf6b98` | MIT |
| `MojoSDL-source-c63845bd49c5.zip` | https://github.com/MojoLauncher/MojoSDL | `c63845bd49c5a7667d1de0f6134f85ed1ccc8889` | zlib |

Os commits dos três submódulos são os apontados pelo MojoLauncher fixado acima. As licenças e avisos de terceiros encontrados nos fontes também foram mantidos dentro de cada pacote; alguns subdiretórios têm condições próprias que devem ser respeitadas. Consulte os arquivos de licença originais antes de redistribuir ou incorporar os componentes.

## Conteúdo e verificação

O pacote Mojo contém os códigos Java, JNI/C/C++, manifesto, recursos textuais, scripts e configurações de build disponíveis no upstream que passaram pelo filtro. Inclui, por exemplo, `GameRunner`, `JavaRunner`, `GameActivity`, `CallbackBridge`, implementação de hooks nativos, `CMakeLists.txt`, código de entrada, renderização e gerenciamento de runtimes. Os pacotes separados contêm os fontes textuais dos submódulos. Eles não formam um checkout completo que possa ser compilado imediatamente.

Cada `NEXUS_SOURCE_INVENTORY.json` lista origem, commit, arquivos incluídos, SHA-256, Git blob e exclusões. Antes de empacotar, o conteúdo de cada arquivo rastreado foi comparado ao Git blob da árvore do commit original; o conteúdo incluído foi conferido novamente depois. Arquivos omitidos pelo arquivo de distribuição upstream foram consultados separadamente no mesmo commit. Links simbólicos são registrados no inventário e armazenados como entradas de link Unix; extratores podem não preservá-los. Não extraia esses pacotes sobre instalações ou dados existentes sem antes revisar os caminhos e links.

| Pacote | Fontes/textos | Omitidos | SHA-256 do ZIP |
| --- | ---: | ---: | --- |
| MojoLauncher | 608 | 75 | `7085c8cf510ba7f52fe0a957a676d259998736a6d0018947718e3b25c5ffa7b5` |
| glfw | 193 | 2 | `3aeeea545c5e3685e3afe8a13b8d6f5abd05f99b188c9065ddc18f4b656278d0` |
| mojoexec | 26 | 0 | `a0b095319874d290a3bef0a0b87b02017fa25f1645c818a4e6cf2388834af63e` |
| MojoSDL | 2276 | 134 | `256d7aeebf073dc89d88bd5f4143330a18fcaa0ea2fc5e30148f86b783a3e9c2` |

O filtro exclui bibliotecas e executáveis binários, arquivos compactados, fontes tipográficas, imagens e outros recursos não textuais. Consulte a lista exata no inventário de cada ZIP. Isso não equivale a trazer todos os recursos necessários para construir ou executar o Mojo. Os pacotes de JVM Java 17 e 21 ARM64 já presentes no Nexus são mantidos separadamente.

O submódulo `NoBlocklist` está apontado pelo Mojo no commit `f4209d4755d6af6a19fedbe578313e29ebfc45ff` (https://github.com/MojoLauncher/NoBlocklist), mas não foi copiado porque não foi identificada uma licença no repositório fixado. Outras dependências, como LWJGL, GL4ES, áudio, AWT e runtimes, não estão integralmente fornecidas por estes pacotes e exigem fontes, licenças, integração e validação próprias.

## Limites para o Nexus

O Mojo usa `JNI_CreateJavaVM` e `libjvm`; o protótipo isolado do Nexus usa `JLI_Launch` e `libjli`. Não são intercambiáveis por simples cópia. Antes de ativar qualquer lançamento são necessários adaptação ao Nexus, revisão de segurança, bibliotecas e recursos adequados, renderer, áudio, entrada, lifecycle, autenticação e teste real em Android ARM64. Não foram executados Minecraft, JARs, runtimes baixados ou binários, nem compilado Android durante esta coleta.
