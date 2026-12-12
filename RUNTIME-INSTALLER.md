# Instalador de runtimes Java ARM64

O fluxo ativo do aplicativo é `RuntimeManager.installPinnedPojavAsync` → `PinnedPojavRuntimeInstaller` → `RuntimeRegistry` → `PinnedRuntimeReceiptStore`.

## Verificação e instalação

Para Java 8, 17, 21 e 25, o instalador baixa o pacote oficial Mojo/Pojav Android ARM64 pela URL HTTPS fixada no código e verifica o SHA-256 completo antes de extrair qualquer payload. O ZIP multi-arquitetura pode conter `universal.tar.xz`, `bin-arm64.tar.xz`, `bin-arm.tar.xz`, `bin-x86.tar.xz`, `bin-x86_64.tar.xz` e `version`. O instalador valida e descarta os payloads das outras arquiteturas (sem extraí-los), aplicando limites por arquivo e total; somente `universal.tar.xz` e `bin-arm64.tar.xz` são extraídos para staging privado. Membros desconhecidos, duplicados ou diretórios são recusados. Os dois TAR.XZ selecionados são decodificados com limites de tamanho/memória e validados antes do rename final.

A validação estrutural exige `release` com a versão esperada, `bin/java` ELF64 AArch64 executável, exatamente uma `libjvm.so` ELF64 AArch64 e exatamente uma `libjli.so` ELF64 AArch64 em layouts reconhecidos. Java 8 também passa pela inspeção adicional de `Java8AndroidRuntimeInspector`.

Depois da validação, o instalador registra o runtime no `RuntimeRegistry` e persiste um recibo autenticado por HMAC no Android Keystore. Na próxima abertura, o recibo e a impressão digital completa da árvore são revalidados antes de liberar a seleção.

## Recuperação sem sobrescrever

Se o processo Android for encerrado depois do rename final, mas antes de salvar o recibo, a pasta pode existir sem estar registrada. O instalador baixa novamente o pacote oficial fixado, confere o SHA-256, extrai para uma pasta temporária e compara o fingerprint completo com a pasta existente. Somente conteúdo idêntico pode ser recuperado; conteúdo diferente ou redirecionado é preservado e recusado. Nenhuma pasta de runtime existente é apagada ou sobrescrita.

## Armazenamento e limites

O espaço livre é verificado por pacote com base nos limites máximos de download/extração e uma margem de segurança. Na recuperação, o instalador também inclui o tamanho real da pasta existente que será preservada enquanto a nova extração temporária é comparada. Não é necessário reservar 2,25 GiB antes de verificar instalações existentes ou instalar uma única versão.

Os testes host verificam parsers, limites, hashes, extração TAR.XZ, validação estrutural e comportamento de registro. Eles não executam os binários ARM64, não carregam a JVM no Android e não iniciam Minecraft. A execução real ainda depende da ponte Android/JNI/JLI, bibliotecas nativas, renderizador e janela do jogo.
