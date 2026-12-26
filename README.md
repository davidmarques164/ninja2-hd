# ninja2-hd

Repositório separado do CloudStream com o provider **Rede Canais HD** (www.redecanaishd.host).
Independente do ninja2: não usa RcEngine (o player deste site é outro).

- `RedeCanaisHDProvider/` → plugin (RedeCanaisHDPlugin + RedeCanaisHDProvider)
- `atualizar.ps1` → sobe a versão, compila, atualiza o plugins.json e envia ao GitHub

Primeira vez (repositório vazio criado em github.com/new, público, sem README):
```
git init
git branch -M main
git remote add origin https://github.com/davidmarques164/ninja2-hd.git
powershell -ExecutionPolicy Bypass -File .\atualizar.ps1
```
Link da extensão: `https://raw.githubusercontent.com/davidmarques164/ninja2-hd/main/repo.json`

Logs: `adb logcat -s RedeCanaisHD`

## Versão 5

Atualiza o domínio para `www.redecanaishd.host`. A leitura de filmes e séries na página inicial identifica os blocos pelo rótulo. Os episódios já renderizados são preservados se a API de temporadas não responder. O índice contém tamanho e SHA-256 do pacote.

O pacote foi compilado em DEX e testado no núcleo JVM do Lume com respostas de catálogo, busca e detalhes registradas no HAR, sem publicar o HAR. A consulta ao domínio ao vivo recebeu HTTP 403 no ambiente de teste. Reprodução e execução no CloudStream Android ainda não foram validadas. Use apenas conteúdo ao qual tenha acesso autorizado.
