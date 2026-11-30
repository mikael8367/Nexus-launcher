# Ponte experimental JLI para Android

A integração acrescenta uma chamada real ao símbolo exportado `JLI_Launch`; ela não cria uma JVM a partir do processo ART e não está conectada à UI nem ao botão Jogar. Por padrão, `AndroidJliLaunchService.launch(..., allowRiskOfProcessExit, ...)` rejeita a operação. Só prossiga passando `true` deliberadamente, depois de avaliar o risco.

## Isolamento e pré-condições

- O manifesto registra o serviço `:jli_runtime`, não exportado. A chamada nativa só é aceita dentro desse processo dedicado. `JLI_Launch` pode chamar `exit()`; nesse caso o processo do serviço pode morrer e a conexão retorna erro, sem encerrar o processo principal do launcher. Não é um UID Android isolado.
- Requer Android API 23+, `arm64-v8a` e seleção recém-revalidada por `RuntimeRegistry.select`, compatível e Java 8, 17 ou 21. O runtime deve estar no armazenamento privado do app, ter `bin/java` executável e `lib/libjli.so`. `argv[0]` deve ser o caminho canônico de `bin/java`.
- `independentlyTrustedLibJliSha256` precisa ser obtido de fonte confiável e independente. O bridge compara o hash antes de carregar o mesmo descritor de arquivo, limita a 256 argumentos/64 KiB, rejeita NUL, confirma que `JLI_Launch` pertence ao arquivo validado e não registra caminhos, argumentos ou exceções sensíveis.
- `dlopen` também executa construtores e carrega dependências `DT_NEEDED`. O digest do `libjli.so` sozinho **não autentica** essas dependências nem substitui validação da árvore completa do runtime; use apenas runtime privado, imutável e previamente verificado, e não forneça um hash calculado do próprio arquivo como se fosse atestado.
- Um processo de serviço aceita uma única tentativa. O `libjli` permanece mapeado até o processo terminar; descarregá-lo depois de `JLI_Launch` retornar pode ser inseguro. Uma saída/crash do processo remoto pode impedir callback, exceto pela notificação de desconexão do Binder.

## Teste host

`JliLaunchBridgeHostSelfTest` compila uma biblioteca JLI falsa em tempo local, confirma os argumentos/sentinela e exercita hash incorreto, argumento NUL, símbolo ausente e arquivo não-ELF. O teste não baixa nem executa um runtime Java Android verdadeiro. O helper `scripts/test-jli-host.sh` usa JDK 8 e compilador C++ disponíveis, criando os binários temporários em `/dev/shm`.

A existência de `JLI_Launch` não prova que determinado runtime, bibliotecas Android, OpenAL/GLFW/GL4ES, jogo ou mod loader funcione. Ainda faltam validação em dispositivo ARM64, teste com OpenJDK Android real e integração explícita de uma futura pipeline de inicialização; portanto, a ponte permanece experimental e desligada por padrão.
