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
