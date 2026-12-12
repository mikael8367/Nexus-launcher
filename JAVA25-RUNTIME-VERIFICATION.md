# Verificação do runtime Mojo Java 25 ARM64

## Estado atual

Os dois arquivos Java 25 ARM64 estão versionados em `third_party/mojolauncher-runtimes/java25/`:

- `universal.tar.xz`: 23.544.992 bytes; SHA-256 `b499d888d76a9c5d8fa16dad6515db3b3a706446c79d3bad5981f84cf09f3fab`.
- `bin-arm64.tar.xz`: 5.687.504 bytes; SHA-256 `d72f8a4a6d48b170ee26638aa3c31970518cbc2af809df1eed024c5882fb7e09`.
- `version`: manifesto original de quatro entradas, com o SHA-256 fixado `43a93bebe9f9e9edd7c12cd7650deabdbc002e5bf63d65eaa56e95d0b4fe0df3`.

A importação foi realizada pelo workflow [Import signed Mojo Java 25 ARM64 runtime](https://github.com/mikael8367/Nexus-launcher/actions/workflows/import-mojo-java25-runtime.yml). A execução terminou com sucesso: ambos os hashes conferiram; o certificado foi comparado ao fingerprint DER fixado; ambas as assinaturas RSA/SHA-256 foram verificadas; os fluxos XZ foram testados; e o layout TAR foi inspecionado para os arquivos essenciais. O commit que adicionou os dois arquivos é `988801f` (na branch `main`).

## Fonte upstream fixada

- Manifesto e arquivos: [MojoLauncher/jre-download, commit faac2844d29d8d1419bf8bd9e291317641dbca47, components/jre-25](https://github.com/MojoLauncher/jre-download/tree/faac2844d29d8d1419bf8bd9e291317641dbca47/components/jre-25).
- Certificado: [MojoLauncher/MojoLauncher, commit 510e12ee6825c77f6db61b8d3025841ef7b6c1e9](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/assets/cert.pem).
- Fingerprint SHA-256 do certificado DER: `1898586e410b91ff6697d344eb371ece02c556df2c8b4a8713f66affc0ec6f1b`.
- Fingerprint SHA-256 da chave SubjectPublicKeyInfo: `c376fb3a63dafecc24dbed737a2ab7457a5f81cf1d158798b55c0f2b824babfd`.

O manifesto Java 25 contém quatro linhas, nesta ordem: `universal.tar.xz`, `bin-arm64.tar.xz`, `bin-x86_64.tar.xz`, `bin-arm.tar.xz`. Java 17 e 21 usam cinco entradas; o verificador mantém as listas separadas por versão e rejeita nomes ou ordem inesperados.

## Código no Nexus Launcher

`MojoRuntimePackageVerifier` agora valida Java 17, 21 e 25 com hashes fixos dos manifestos e arquivos e verificação de assinatura SHA256withRSA usando o certificado/chave fixados. Para Java 25, ele usa os hashes acima.

`MojoVerifiedPairRuntimeInstaller` aceita Java 25 além de 17 e 21. Ele verifica cópias privadas dos arquivos e executa staging XZ/TAR com cotas e validação de layout. O extrator materializa links simbólicos como cópias regulares e resolve referências futuras depois que ambos os arquivos TAR foram lidos; ciclos, caminhos que escapam, diretórios e destinos inexistentes continuam sendo rejeitados.

## Limitações não resolvidas

- O instalador pareado recebe os arquivos já disponíveis localmente; não baixa, não registra no `RuntimeRegistry`, não está ligado ao `RuntimeManager`/interface e não autoriza execução.
- `launchable` permanece `false`; o staging e a verificação de cabeçalhos ELF não provam que a JVM carregue no Android.
- A importação no GitHub Actions validou assinatura, integridade XZ e estrutura essencial, mas não executou a JVM nem Minecraft.
- Ainda faltam teste de instalação e carregamento em dispositivo Android ARM64 e integração ao fluxo completo do launcher.
