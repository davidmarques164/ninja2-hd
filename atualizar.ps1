# atualizar.ps1 - sobe a versao, compila e atualiza os plugins.json (varios modulos)
# Coloque na raiz do projeto (C:\Users\David Peter\Desktop\ninja2-hd) e rode:
#   powershell -ExecutionPolicy Bypass -File .\atualizar.ps1
#       -> todos os modulos do settings.gradle.kts, cada um com versao + 1
#   powershell -ExecutionPolicy Bypass -File .\atualizar.ps1 -Modulos RedeCanaisTVProvider
#       -> so o modulo indicado (separe varios com virgula)
#   powershell -ExecutionPolicy Bypass -File .\atualizar.ps1 -Modulos RedeCanaisProvider -Versao 5
#       -> versao exata (so com UM modulo)
# No fim faz git add/commit/push sozinho. Para nao enviar: ... -SemPush
#   Mensagem propria do commit: ... -Mensagem "corrige busca"
# Se algum plugins.json estiver fora da pasta do projeto:
#   ... -PluginsJson "C:\caminho\repo\plugins.json","C:\Users\David Peter\Desktop\ninja2-hd\plugins.json"

param(
    [string[]]$Modulos = @(),
    [int]$Versao = 0,
    [string[]]$PluginsJson = @(),
    [switch]$SemPush,
    [string]$Mensagem = ''
)

$ErrorActionPreference = 'Stop'
$raiz = $PSScriptRoot
$utf8 = New-Object System.Text.UTF8Encoding $false   # UTF-8 sem BOM

function Ler([string]$p)                { [System.IO.File]::ReadAllText($p) }
function Gravar([string]$p, [string]$t) { [System.IO.File]::WriteAllText($p, $t, $utf8) }

# 0) modulos: os informados ou todos os include("...") do settings.gradle.kts
if ($Modulos.Count -eq 0) {
    $settings = Ler (Join-Path $raiz 'settings.gradle.kts')
    $Modulos = [regex]::Matches($settings, '(?m)^\s*include\(\s*"([^"]+)"\s*\)') | ForEach-Object { $_.Groups[1].Value }
}
$Modulos = @($Modulos | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim().TrimStart(':') } | Where-Object { $_ })
if ($Modulos.Count -eq 0) { throw 'Nenhum modulo encontrado no settings.gradle.kts' }
if ($Versao -gt 0 -and $Modulos.Count -gt 1) { throw '-Versao so pode ser usado com um unico modulo (use -Modulos)' }
Write-Host "Modulos: $($Modulos -join ', ')" -ForegroundColor Cyan

# 1) versao em cada build.gradle.kts
$versoes = @{}
foreach ($mod in $Modulos) {
    $gradle = Join-Path $raiz "$mod\build.gradle.kts"
    if (-not (Test-Path $gradle)) { throw "Nao achei $gradle" }
    $txt = Ler $gradle
    $m = [regex]::Match($txt, '(?m)^\s*version\s*=\s*(\d+)')
    if (-not $m.Success) { throw "Linha 'version = N' nao encontrada em $gradle" }
    $atual = [int]$m.Groups[1].Value
    $nova = if ($Versao -gt 0) { $Versao } else { $atual + 1 }
    Gravar $gradle ([regex]::Replace($txt, '(?m)^(\s*version\s*=\s*)\d+', "`${1}$nova"))
    $versoes[$mod] = $nova
    Write-Host "$mod : $atual -> $nova" -ForegroundColor Cyan
}

# 2) compilar todos de uma vez
Push-Location $raiz
try {
    # @(...) garante lista: com um modulo so, uma string seria "espalhada" letra por letra (":", "A", ...)
    $tarefas = @($Modulos | ForEach-Object { ":$($_):make" })
    & .\gradlew.bat @tarefas
    if ($LASTEXITCODE -ne 0) {
        $dica = ($Modulos | ForEach-Object { "-Modulos $_ -Versao $($versoes[$_])" }) -join '  |  '
        throw "make falhou (codigo $LASTEXITCODE). As versoes ja subiram; depois de corrigir, rode de novo com: $dica"
    }
} finally { Pop-Location }

# 3) .cs3 de cada modulo: tamanho e copia para a raiz (o plugins.json aponta para a raiz do repo)
$tamanhos = @{}
$hashes = @{}
foreach ($mod in $Modulos) {
    $cs3 = Join-Path $raiz "$mod\build\$mod.cs3"
    if (-not (Test-Path $cs3)) { throw "Nao achei $cs3 depois do make" }
    $tamanhos[$mod] = (Get-Item $cs3).Length
    $hashes[$mod] = "sha256-" + (Get-FileHash -LiteralPath $cs3 -Algorithm SHA256).Hash.ToLowerInvariant()
    Copy-Item $cs3 (Join-Path $raiz "$mod.cs3") -Force
    Write-Host "$mod.cs3 copiado para a raiz (fileSize $($tamanhos[$mod]))" -ForegroundColor Cyan
}

# 4) plugins.json: atualiza so a entrada de cada modulo (pelo internalName)
if ($PluginsJson.Count -eq 0) {
    $PluginsJson = Get-ChildItem $raiz -Recurse -Filter plugins.json -File |
        Where-Object { $_.FullName -notmatch '\\(build|\.gradle|node_modules)\\' } |
        ForEach-Object { $_.FullName }
}
if ($PluginsJson.Count -eq 0) { Write-Warning 'Nenhum plugins.json encontrado. Use -PluginsJson "caminho1","caminho2".' }

foreach ($p in $PluginsJson) {
    $j = Ler $p
    foreach ($mod in $Modulos) {
        $script:achou = $false
        # cada entrada e um objeto { ... } sem objetos aninhados
        $j = [regex]::Replace($j, '\{[^{}]*\}', {
            param($bloco)
            $b = $bloco.Value
            if ($b -match ('"internalName"\s*:\s*"' + [regex]::Escape($mod) + '"')) {
                $script:achou = $true
                $b = [regex]::Replace($b, '("version"\s*:\s*)\d+',  "`${1}$($versoes[$mod])")
                $b = [regex]::Replace($b, '("fileSize"\s*:\s*)\d+', "`${1}$($tamanhos[$mod])")
                $b = [regex]::Replace($b, '("fileHash"\s*:\s*")[^"]*"', ('${1}' + $hashes[$mod] + '"'))
            }
            $b
        })
        if ($script:achou) {
            Write-Host "Atualizado: $p -> $mod (version=$($versoes[$mod]), fileSize=$($tamanhos[$mod]))" -ForegroundColor Green
        } else {
            Write-Warning "$p nao tem entrada com internalName '$mod'"
        }
        $script:achou = $false
    }
    Gravar $p $j
}

# 5) GitHub: add + commit + push (o app baixa o .cs3 e o plugins.json direto do repositorio)
if ($SemPush) { Write-Host 'Push nao feito (-SemPush).' -ForegroundColor Yellow; return }
Push-Location $raiz
try {
    if (-not (Get-Command git -ErrorAction SilentlyContinue)) { throw 'git nao encontrado. Instale o Git para Windows.' }
    if (-not (Test-Path (Join-Path $raiz '.git'))) {
        throw 'Esta pasta ainda nao esta ligada ao GitHub. Rode uma vez: git init; git branch -M main; git remote add origin https://github.com/USUARIO/REPO.git'
    }
    $resumo = ($Modulos | ForEach-Object { "$_ v$($versoes[$_])" }) -join ', '
    $msg = if ($Mensagem) { "$resumo - $Mensagem" } else { $resumo }
    git add -u
    if ($LASTEXITCODE -ne 0) { throw "git add falhou" }
    foreach ($mod in $Modulos) { git add -- "$mod" "$mod.cs3" }
    if ($LASTEXITCODE -ne 0) { throw 'git add falhou' }
    git diff --cached --quiet
    if ($LASTEXITCODE -eq 0) { Write-Host 'Nada novo para enviar.' -ForegroundColor Yellow; return }
    git commit -m $msg
    if ($LASTEXITCODE -ne 0) { throw 'git commit falhou' }
    $branch = (git rev-parse --abbrev-ref HEAD).Trim()
    git push -u origin $branch
    if ($LASTEXITCODE -ne 0) { throw 'git push falhou (login do GitHub? rode git push manualmente para ver o erro)' }
    $troca = 'https://raw.githubusercontent.com/$1/' + $branch + '/repo.json'
    $url = (git remote get-url origin).Trim() -replace '^https://github.com/(.+?)(\.git)?$', $troca
    Write-Host "Enviado: $msg" -ForegroundColor Green
    Write-Host "Link da extensao: $url" -ForegroundColor Green
} finally { Pop-Location }
