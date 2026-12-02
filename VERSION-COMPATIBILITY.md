# Compatibilidade de versões do Minecraft Java

## Catálogo e instalação vanilla

O launcher consulta o manifesto oficial do Mojang em tempo de execução. Não mantém uma lista fixa de releases. O catálogo preserva a ordem oficial e inclui os tipos reconhecidos:

- `release`: versões estáveis.
- `snapshot`: snapshots de desenvolvimento.
- `old_beta`: versões beta antigas.
- `old_alpha`: versões alpha antigas.

O instalador vanilla aceita esses quatro tipos quando a entrada existe no manifesto e os metadados publicados contêm os artefatos necessários. Ele exige um JAR de cliente e uma classe principal válidos; baixa bibliotecas permitidas pelas regras do manifesto e instala assets quando a versão fornece `assetIndex`. Metadados antigos com `minecraftArguments` são reconhecidos pelo preparador, além do formato moderno `arguments`.

## Java

A exigência de Java é lida de `javaVersion.majorVersion`. Para metadados antigos sem esse campo, a política de compatibilidade usa Java 8 como padrão histórico. Isso identifica a versão exigida, mas não significa que todos os runtimes Android estejam instalados, registrados ou aptos a executar o jogo.

## Mod loaders

A disponibilidade de Forge, Fabric, Quilt, NeoForge e OptiFine é independente da disponibilidade da versão vanilla. Cada loader só deve aparecer como instalável quando sua fonte oficial oferecer uma build para aquela versão. Fabric e Quilt não oferecem builds oficiais para versões anteriores a 1.14; OptiFine ainda tem catálogo explicitamente limitado no código. Não se deve inventar compatibilidade nem forçar uma instalação incompatível.

## Limite importante: instalação não é execução

O suporte de catálogo e download não prova que todas as versões iniciam no Android. A execução ainda depende de runtime Java Android ARM64 adequado, bibliotecas nativas Android, camada LWJGL/GLFW, renderer, áudio, entrada e argumentos específicos da versão. Nativos Linux/Windows/macOS do manifesto Mojang não são substitutos de bibliotecas Android ARM64.

O launcher permanece sem declarar qualquer versão como funcional até testes reais de inicialização no Android. A primeira validação de execução continua sendo Minecraft 1.12.2 Vanilla; depois disso, as demais famílias devem ser testadas por faixa de Java e arquitetura de bibliotecas.
