# Nexus Launcher — base Android

Protótipo nativo Java para Android, em paisagem, com navegação inferior (Início, Versões, Mod loaders, Contas e Configurações), preferências locais persistentes e uma primeira integração com o contrato do catálogo.

A aba **Contas** permite criar, selecionar e editar vários perfis Offline locais. Os nomes aceitos seguem o formato de jogador do Minecraft (3–16 caracteres ASCII: letras, números e `_`); o app deriva o UUID offline convencional do nome e salva os perfis em preferências privadas. Há interfaces experimentais para login Microsoft (navegador oficial com authorization code + PKCE) e Ely.by; a autenticação real ainda não foi validada. O login Microsoft abre diretamente ao tocar no botão somente quando o desenvolvedor configurar o client ID público e o redirect Android registrados no Microsoft Entra em `app/src/main/res/values/microsoft_oauth.xml`. Enquanto estiverem vazios, o app informa que a configuração do launcher está pendente; jogadores não devem inserir esses identificadores. Nunca inclua client secret no APK. As contas ainda não estão ligadas à execução do jogo. Perfil Offline não autentica nem permite afirmar que o jogo ou servidores funcionarão. Há cadastro local de nomes e URLs HTTPS de servidores personalizados; isso não implementa autenticação Yggdrasil nem integração Authlib e não testa a compatibilidade do servidor. MCP não é um protocolo de autenticação configurado neste projeto.

## Estado honesto

- A interface integra o `CatalogClient` e os modelos em `br.com.nexuslauncher.data`: consulta o manifesto do Minecraft e oferece builds de Fabric, Quilt e Forge. NeoForge não está integrado; conectividade e resultados ainda precisam de validação dentro do app.
- A aba **Versões** e a tela **Início** têm a ação explícita **Preparar versão selecionada**. Só versões do tipo `release` presentes no catálogo são aceitas. Após confirmação clara, `VanillaInstaller` baixa dados oficiais vanilla (manifesto/JSON, cliente, bibliotecas compatíveis com suas regras e recursos), para o armazenamento privado do app, usando verificações e limites implementados pelo próprio instalador. Há progresso por etapa, erros e cancelamento; a atividade bloqueia instalações concorrentes e cancela o trabalho ao ser destruída. Não se estima tamanho antes de iniciar, então o aviso informa que pode chegar a vários GB.
- A preparação é **somente download de dados**, não instalação executável: o instalador omite bibliotecas nativas desktop para Android e não baixa/configura runtime Java ARM64, LWJGL, GLFW/OpenAL, renderer/bridge Android ou autenticação. Perfis offline não mudam essa limitação. Nenhuma versão ou loader está validado para jogar.
- O botão **Jogar** continua sem ação de lançamento e não baixa arquivos. Informa explicitamente que runtime Java ARM64, ponte de execução Android e renderizador compatível não estão configurados; os fluxos Microsoft/Ely.by também seguem sem validação real.
- A integração visual com `VanillaInstaller`, o comportamento de cancelamento/progresso e a compilação ainda não foram validados em Android/dispositivo. Não há teste afirmado como executado.
- O repositório contém o binário GL4ES ARM64 do MojoLauncher e arquivos de runtime Mojo Java 17/21, além de snapshots de fontes GLFW e SDL. A presença dos arquivos não significa integração funcional. Java 8, LWJGL 2/3 para Android, GLFW/SDL compilados, OpenAL, Zink, Caciocavallo e as demais pontes nativas ainda precisam ser incluídos ou integrados e validados. O GL4ES ainda não está conectado ao renderizador e não foi testado em Android.
- Nenhum APK foi gerado.

## Construir e testar

Com Android Studio/SDK instalado, abrir a pasta do projeto e sincronizar Gradle; compilar com `./gradlew assembleDebug` quando houver Gradle Wrapper, ou pelo Android Studio. O SDK Android 35 e o plugin Android Gradle 8.7.3 são declarados no projeto. Instalar em emulador/dispositivo e verificar: orientação paisagem; cinco abas; perfis Offline; catálogo; preferências; aviso de confirmação antes de qualquer download; download de uma release, progresso, erro, cancelamento e prevenção de tarefas duplicadas; e que **Jogar** nunca tenta iniciar o jogo. Testar também pouca conexão, armazenamento insuficiente, saída/recriação da Activity e retomada após cancelamento.

O módulo `data` e suas assinaturas estão presentes, mas a compilação e a execução ainda precisam ser validadas. Este repositório não inclui Gradle Wrapper, runtime ou credenciais; o projeto evita dependências externas além do plugin Android Gradle declarado.

## Próximas etapas

1. Integrar e validar o cliente de catálogo e seus modelos, incluindo versões indisponíveis/erros e cobertura de testes.
2. Definir autenticação legítima e segura e política de armazenamento de tokens.
3. Projetar runtime Java compatível com Android e validar dispositivos, memória, controles e desempenho antes de prometer execução.
4. Validar em Android o fluxo de download vanilla já conectado; depois ampliar instalação segura/cancelável para loaders e recuperação de falhas, sem pedir permissões desnecessárias.
5. Fazer testes em dispositivos reais e em cada versão/loader efetivamente suportado.
