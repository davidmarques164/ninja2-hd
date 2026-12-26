# ninja2-hd

Repositório separado do CloudStream com o provider **Rede Canais HD** (www.redecanaishd.host).
Independente do ninja2: não usa RcEngine (o player deste site é outro).

- `RedeCanaisHDProvider/` → plugin (RedeCanaisHDPlugin + RedeCanaisHDProvider)
- `atualizar.ps1` → sobe a versão, compila, atualiza o plugins.json e envia ao GitHub

## Uso no Windows

Extraia a pasta inteira, inclusive .git. O pacote v5 está pronto para instalar. Para compilar a próxima versão, abra o PowerShell na pasta ninja2-hd, com o JDK 17, Android SDK 35 e Git configurados.

```powershell
powershell -ExecutionPolicy Bypass -File .\atualizar.ps1
```

O script incrementa a versão, executa o Gradle, copia o .cs3, atualiza o tamanho e SHA-256 no índice e envia ao GitHub usando seu login local. Para apenas compilar e atualizar os arquivos locais, use -SemPush. Para repetir uma compilação, informe -Versao com o número desejado.

Link da extensão: `https://raw.githubusercontent.com/davidmarques164/ninja2-hd/main/repo.json`

Logs: `adb logcat -s RedeCanaisHD`

## Versão 5

Atualiza o domínio para `www.redecanaishd.host`. A leitura de filmes e séries na página inicial identifica os blocos pelo rótulo. Os episódios já renderizados são preservados se a API de temporadas não responder. O índice contém tamanho e SHA-256 do pacote.

O pacote foi compilado em DEX e testado no núcleo JVM do Lume com respostas de catálogo, busca e detalhes registradas no HAR, sem publicar o HAR. A consulta ao domínio ao vivo recebeu HTTP 403 no ambiente de teste. Reprodução e execução no CloudStream Android ainda não foram validadas. Use apenas conteúdo ao qual tenha acesso autorizado.
