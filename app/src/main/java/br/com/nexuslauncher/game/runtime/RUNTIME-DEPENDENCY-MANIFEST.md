# Manifesto estrito de runtime (pré-voo estático)

`RuntimeDependencyManifest` e `RuntimeDependencyManifestPreflight` acrescentam uma verificação independente antes de qualquer consumidor considerar carregar bibliotecas nativas. São dados e verificação estática: não há download, assinatura/fonte de confiança embutida, extração, execução, `System.load*`, criação de VM ou autorização de jogo.

O formato ASCII estrito v1 usa LF, sem comentários nem linhas vazias. O arquivo do manifesto deve ficar **fora** de `JAVA_HOME`, para que o inventário seja exatamente o conjunto de arquivos descrito:

```text
NEXUS-RUNTIME-MANIFEST<TAB>1
runtime<TAB><id registrado><TAB><8|17|21>
component<TAB><id-dependência>
file<TAB><id-dependência><TAB><caminho relativo><TAB><sha256 de 64 hex>
```

Substitua `<TAB>` por um caractere TAB real. Declare componentes antes dos arquivos; cada componente precisa ter ao menos um arquivo. Cada caminho e hash são únicos. O caminho admite somente segmentos ASCII seguros, sem caminho absoluto, `.`/`..`, barra invertida ou unidade Windows. O manifesto rejeita campos desconhecidos, duplicatas, componentes não usados, entradas ausentes e tamanhos excessivos.

## Integração ao fluxo existente

Após o instalador verificado registrar o resultado, passe o manifesto obtido por canal confiável à chamada abaixo em uma thread de trabalho:

```java
RuntimeDependencyManifest manifest = RuntimeDependencyManifest.parse(manifestText);
RuntimeDependencyManifestPreflight.RegisteredReport result =
        RuntimeDependencyManifestPreflight.inspectRegistered(
                runtimeManager.registry(), runtimeId, javaMajor, manifest);
if (!result.filesValidated) {
    // Bloquear qualquer handoff; não passar caminhos a um loader.
}
```

`inspectRegistered` exige que `RuntimeRegistry.select` reconheça a instalação autenticada nesta sessão e revalide sua árvore. O pré-voo seguinte calcula SHA-256 de todos os arquivos manifestados, recusa arquivos/diretórios extras, itens ausentes, links simbólicos e alterações observáveis durante a leitura. Qualquer falha do manifesto retira a autorização em memória do registro; arquivos instalados não são apagados nem alterados. O resultado positivo não é uma permissão de carregamento. Se o manifesto passar, a camada existente `RegisteredRuntimeLibraryPreflight.inspect(registry, runtimeId, javaMajor)` ainda pode ser executada para sua verificação ELF estática; exija também `artifactsValidated=true`. Nenhuma das duas verificações testa Bionic em aparelho ou autoriza carga.

**Confiança:** hashes só detectam adulteração em relação ao manifesto recebido. Um atacante que possa trocar manifesto e arquivos juntos não é barrado por esta classe. O chamador precisa autenticar independentemente a origem e integridade do manifesto (por exemplo, política de assinatura/chave definida fora deste escopo); não trate HTTPS ou um hash fornecido pelo mesmo canal como autenticação do publicador. Não há chave, URL, serviço ou fornecedor inventado aqui.

**Limites de plataforma:** esta passagem não valida cabeçalhos ELF, símbolos JNI, `DT_NEEDED`, construtores, ABI AArch64, Bionic, permissões, condições de corrida de sistema de arquivos contra um processo hostil, nem compatibilidade/inicialização no Android. A árvore deve permanecer privada e estável durante e após a inspeção; valide ELF/Bionic em aparelho antes de qualquer futura carga. Mesmo `filesValidated=true` não cria VM, não chama `main` e não prova que o Minecraft iniciará.

## Teste host sem SDK/NDK/rede

Execute `scripts/test-runtime-manifest-host.sh` com `JAVA_HOME` apontando para JDK 8. Ele compila apenas estas classes e dependências estáticas necessárias, usando bytes sintéticos e stub de constantes Android; não baixa nem carrega binários. Os casos incluem hashes válidos/adulterados, inventário extra/incompleto, identidade, diretório vazio extra, links simbólicos de arquivo/pasta/raiz, gramática e recusa de runtime sem registro nesta sessão.
