# Nexus Launcher — base Android

Protótipo nativo Java para Android, em paisagem, com navegação inferior (Início, Versões, Mod loaders, Contas e Configurações), preferências locais persistentes e uma primeira integração com o contrato do catálogo.

A aba **Contas** permite criar, selecionar e editar vários perfis Offline locais. Os nomes aceitos seguem o formato de jogador do Minecraft (3–16 caracteres ASCII: letras, números e `_`); o app deriva o UUID offline convencional do nome e salva os perfis em preferências privadas. Há interfaces experimentais para login Microsoft (navegador oficial com authorization code + PKCE) e Ely.by; a autenticação real ainda não foi validada. O login Microsoft abre diretamente ao tocar no botão somente quando o desenvolvedor configurar o client ID público e o redirect Android registrados no Microsoft Entra em `app/src/main/res/values/microsoft_oauth.xml`. Enquanto estiverem vazios, o app informa que a configuração do launcher está pendente; jogadores não devem inserir esses identificadores. Nunca inclua client secret no APK. As contas ainda não estão ligadas à execução do jogo. Perfil Offline não autentica nem permite afirmar que o jogo ou servidores funcionarão. Há cadastro local de nomes e URLs HTTPS de servidores personalizados; isso não implementa autenticação Yggdrasil nem integração Authlib e não testa a compatibilidade do servidor. MCP não é um protocolo de autenticação configurado neste projeto.

## Estado honesto

- A interface integra o `CatalogClient` e os modelos presentes em `br.com.nexuslauncher.data`: consulta o manifesto do Minecraft e oferece consultas de builds Fabric, Quilt e Forge. NeoForge não tem endpoint verificado configurado. A conectividade foi apenas testada por resposta HTTP no ambiente de desenvolvimento, não dentro do app.
- O botão **Jogar** é deliberadamente informativo: os fluxos Microsoft e Ely.by são experimentais e ainda não foram validados com autenticação real, e o runtime/motor de execução não existe; o perfil Offline é apenas local. O botão não inicia Minecraft.
- Há uma base de downloads de bibliotecas com verificação de integridade, uma rotina de preparação de perfil Fabric e geração de referência ao instalador Forge. Essas rotinas ainda não estão integradas à interface nem realizam instalação completa; não foram compiladas ou testadas no Android.
- O inventário registra como pendentes Java 8/17/21 ARM64, LWJGL 2/3, GLFW, OpenAL, GL4ES, Zink, Caciocavallo e bibliotecas nativas. Nenhum desses componentes está incluído ou operacional. Versões que exigem outros runtimes também precisam de avaliação.
- Compatibilidade e suporte a loaders/dispositivos não foram validados e não são anunciados como prontos.
- Nenhum APK foi gerado.

## Construir e testar

Com Android Studio/SDK instalado, abrir a pasta do projeto e sincronizar Gradle; compilar com `./gradlew assembleDebug` quando houver Gradle Wrapper, ou pelo Android Studio. O SDK Android 35 e o plugin Android Gradle 8.7.3 são declarados no projeto. Instalar em um emulador/dispositivo Android e verificar: orientação paisagem; cinco abas inferiores; criação, edição, seleção e persistência de perfis Offline; carregamento/erro do catálogo; preferências; avisos de login indisponível e do botão Jogar.

O módulo `data` e suas assinaturas estão presentes, mas a compilação e a execução ainda precisam ser validadas. Este repositório não inclui Gradle Wrapper, runtime ou credenciais; o projeto evita dependências externas além do plugin Android Gradle declarado.

## Próximas etapas

1. Integrar e validar o cliente de catálogo e seus modelos, incluindo versões indisponíveis/erros e cobertura de testes.
2. Definir autenticação legítima e segura e política de armazenamento de tokens.
3. Projetar runtime Java compatível com Android e validar dispositivos, memória, controles e desempenho antes de prometer execução.
4. Implementar downloads com verificação de integridade, instalação segura, cancelamento e recuperação de falhas; obter permissões necessárias somente quando justificadas.
5. Fazer testes em dispositivos reais e em cada versão/loader efetivamente suportado.
