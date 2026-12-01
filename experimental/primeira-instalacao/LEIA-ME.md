# Primeira instalação: protótipo não aplicado

Este ramo guarda um patch de trabalho, não aplicado ao aplicativo. A tela obrigatória não instala os itens e bloqueia o acesso: não aplicar nem liberar sem implementar os instaladores e fontes confiáveis. Inclui alterações locais preexistentes em LauncherActivity, que precisam de revisão manual. O patch possui checklist, testes host e progresso no instalador Java; não valida Android, não instala o jogo e não inclui APK. Os testes host do checklist e progresso passaram; testes adicionais e reconciliação da base são necessários. Houve divergência no manifesto de hash Mojo que precisa ser investigada.

Para revisão técnica, junte as duas partes Base64 na ordem, remova quebras de linha, decodifique Base64 e descompacte gzip. Revise cada hunk antes de aplicar.
