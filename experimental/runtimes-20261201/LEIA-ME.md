# Runtimes Android: trabalho experimental

Este patch inclui a correcao do pin do manifesto Mojo Java 17, testes, planejamento de espaco, e um prototipo de instalador de pares Mojo 17/21. Nao esta aplicado ao aplicativo. Junte as partes em ordem, remova quebras de linha, decodifique Base64 e descompacte gzip para revisao. A parte de espaco ja foi publicada separadamente na main e pode precisar ser omitida ao aplicar.

O manifesto oficial e as assinaturas dos pacotes foram verificados e o teste de metadata passou. O prototipo transacional passou em testes de fixtures com codec XZ simulado, nao com XZ real, e ainda tem limitações de concorrencia e rejeita links TAR. Falta teste Android, downloads autenticados, integracao com UI, Java 8 e validacao funcional. Nao executar nem liberar como pronto. Nenhum APK ou runtime foi iniciado.
