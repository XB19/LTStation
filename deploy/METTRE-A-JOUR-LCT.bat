@echo off
rem Met a jour LCT sur ce PC (station ou bureau) : double-cliquer et suivre les messages. Voir LISEZ-MOI.txt, "Mise a jour".
chcp 65001 >nul
set "LCT_BAT=%~f0"
powershell -NoProfile -ExecutionPolicy Bypass -Command "& ([ScriptBlock]::Create(([IO.File]::ReadAllText($env:LCT_BAT) -split '(?m)^#POWERSHELL#\r?$')[1]))"
set "LCT_CODE=%errorlevel%"
echo.
if not "%LCT_AUTO%"=="1" pause
exit /b %LCT_CODE%
#POWERSHELL#
# 1. trouve LCT / LTStation Station sur ce PC ; 2. prend la derniere version sur GitHub (ou l'installateur pose a cote de ce fichier) ;
# 3. verifie le fichier ; 4. ferme le logiciel, installe, controle, relance.
# Reglages, base de donnees, cles des cartes, acces VPN, journaux et pilote Mifare sont gardes. LCT_AUTO=1 : sans question.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
$here = Split-Path -Parent $env:LCT_BAT
$feed = 'https://github.com/XB19/LTStation/releases/latest/download'
$auto = $env:LCT_AUTO -eq '1'
$log = Join-Path $env:TEMP 'mise-a-jour-lct.log'
Start-Transcript -Path $log -Append | Out-Null

function Step($t) { Write-Host ''; Write-Host "== $t" -ForegroundColor Cyan }
function Stop-Here($t, $code) {
    Write-Host ''
    if ($code -eq 0) { Write-Host $t -ForegroundColor Green } else { Write-Host "ERREUR : $t" -ForegroundColor Red; Write-Host "Journal à envoyer au fournisseur : $log" }
    Stop-Transcript | Out-Null
    exit $code
}

# Valeurs lues une par une : une cle abimee d'un autre logiciel ferait echouer Get-ItemProperty sur tout le registre
function Find-Lct {
    $found = @()
    foreach ($h in @(@('HKCU:', '/currentuser'), @('HKLM:', '/allusers'))) {
        foreach ($k in @(Get-ChildItem "$($h[0])\Software\Microsoft\Windows\CurrentVersion\Uninstall" -ErrorAction SilentlyContinue)) {
            $name = [string]$k.GetValue('DisplayName'); $un = [string]$k.GetValue('UninstallString')
            if (($name -like 'LTStation Station*' -or $name -like 'LCT *') -and $un -match '^"?([^"]+)\\Uninstall LTStation Station\.exe') {
                $exe = Join-Path $Matches[1] 'LTStation Station.exe'
                if (Test-Path -LiteralPath $exe) { $found += [pscustomobject]@{ Dir = $Matches[1]; Exe = $exe; Mode = $h[1]; Version = Get-Version $exe } }
            }
        }
    }
    return $found
}
function Get-Version($file) { $i = (Get-Item -LiteralPath $file).VersionInfo; return [version]('{0}.{1}.{2}' -f $i.FileMajorPart, $i.FileMinorPart, $i.FileBuildPart) }
function Get-Sha512($file) {
    $s = [IO.File]::OpenRead($file)
    try { return [Convert]::ToBase64String([Security.Cryptography.SHA512]::Create().ComputeHash($s)) } finally { $s.Dispose() }
}
function Read-Feed($text) {
    if ($text -notmatch '(?m)^version:\s*([\d.]+)') { return $null }
    $v = $Matches[1]; if ($text -notmatch '(?m)^path:\s*(\S+)') { return $null }
    $p = $Matches[1]; if ($text -notmatch '(?m)^sha512:\s*(\S+)') { return $null }
    return [pscustomobject]@{ Version = [version]$v; File = [IO.Path]::GetFileName($p); Sha = $Matches[1] }
}
function Get-Running($dir) { @(Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.Path -and $_.Path.StartsWith("$dir\", 'OrdinalIgnoreCase') }) }

# ---------------------------------------------------------------- 1. Installation presente
Step 'Recherche de LCT sur ce PC'
$apps = @(Find-Lct)
if ($apps.Count -eq 0) {
    Stop-Here "LCT n'est pas installé dans cette session Windows ($env:USERNAME). Ouvrir la session qui utilise LCT et relancer ce fichier ; pour une première installation, utiliser le kit." 1
}
foreach ($a in $apps) { Write-Host "  version $($a.Version) : $($a.Dir)" }

# ---------------------------------------------------------------- 2. Nouvelle version
Step 'Recherche de la nouvelle version'
$new = $null
try { $new = Read-Feed ((New-Object Net.WebClient).DownloadString("$feed/latest.yml")) } catch { Write-Host "  GitHub injoignable : $($_.Exception.Message)" -ForegroundColor Yellow }
$local = Get-ChildItem -LiteralPath $here -Filter 'LCT-Station-Setup-*.exe' -ErrorAction SilentlyContinue | Sort-Object { Get-Version $_.FullName } | Select-Object -Last 1
$setup = $null
if ($local -and (-not $new -or (Get-Version $local.FullName) -ge $new.Version)) {
    $setup = $local.FullName
    $target = Get-Version $setup
    Write-Host "  version $target : fichier posé à côté de ce programme"
} elseif ($new) {
    $target = $new.Version
    Write-Host "  version $target sur GitHub"
} else {
    Stop-Here "pas d'accès à GitHub. Vérifier Internet, ou copier le fichier LCT-Station-Setup-….exe à côté de ce fichier, puis relancer." 1
}
$todo = @($apps | Where-Object { $_.Version -lt $target })
if ($todo.Count -eq 0) { Stop-Here "LCT est déjà à jour (version $target)." 0 }

if (-not $setup) {
    Step 'Téléchargement (environ 200 Mo)'
    $setup = Join-Path $env:TEMP $new.File
    if (-not ((Test-Path -LiteralPath $setup) -and (Get-Sha512 $setup) -eq $new.Sha)) {
        Remove-Item -LiteralPath $setup -Force -ErrorAction SilentlyContinue
        $done = $false
        if (Get-Command curl.exe -ErrorAction SilentlyContinue) {
            & curl.exe -L --fail --retry 5 --retry-delay 3 --progress-bar -o $setup "$feed/$($new.File)"
            $done = $LASTEXITCODE -eq 0
        }
        if (-not $done) {
            Write-Host '  nouvel essai (sans barre de progression, patienter)...'
            try { (New-Object Net.WebClient).DownloadFile("$feed/$($new.File)", $setup) } catch { Stop-Here "téléchargement interrompu : $($_.Exception.Message). Rien n'a été modifié, relancer ce fichier." 1 }
        }
    }
}
if ($new -and $new.Version -eq $target) {
    if ((Get-Sha512 $setup) -ne $new.Sha) {
        if (-not $local) { Remove-Item -LiteralPath $setup -Force -ErrorAction SilentlyContinue }
        Stop-Here "le fichier d'installation est incomplet ou modifié. Rien n'a été installé : relancer, ou recopier le fichier." 1
    }
    Write-Host '  fichier vérifié'
} else { Write-Host "  fichier non comparé à GitHub : n'utiliser qu'un fichier reçu du fournisseur" -ForegroundColor Yellow }

# ---------------------------------------------------------------- 3. Installation
Step 'Installation'
if (-not $auto) {
    Write-Host 'Le logiciel va être fermé une à deux minutes. Sur le PC de la station, les pompes ne sont pas pilotées pendant ce temps :'
    Write-Host "vérifier qu'aucune distribution n'est en cours."
    if ((Read-Host 'Continuer ? (O/N)') -notmatch '^\s*[oOyY]') { Stop-Here "Mise à jour annulée, rien n'a été modifié." 0 }
}
foreach ($a in $todo) {
    foreach ($p in (Get-Running $a.Dir)) { try { [void]$p.CloseMainWindow() } catch { } }
    for ($i = 0; $i -lt 10 -and (Get-Running $a.Dir).Count; $i++) { Start-Sleep 1 }
    Get-Running $a.Dir | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep 2
    if ((Get-Running $a.Dir).Count) { Stop-Here 'LCT est encore ouvert : le fermer dans toutes les sessions Windows, puis relancer.' 1 }

    $driver = Join-Path $a.Dir 'resources\mifare\mwrf32.dll'
    $hadDriver = Test-Path -LiteralPath $driver
    $opt = @{ FilePath = $setup; ArgumentList = @('/S', $a.Mode); Wait = $true; PassThru = $true }
    if ($a.Mode -eq '/allusers') { $opt.Verb = 'RunAs'; Write-Host '  répondre Oui à la question de Windows' }
    Write-Host '  installation en cours, patienter...'
    try { $code = (Start-Process @opt).ExitCode } catch { Stop-Here "installation refusée : $($_.Exception.Message)" 1 }
    if ($code -ne 0) { Stop-Here "l'installateur s'est arrêté (code $code). Redémarrer le PC, puis relancer ce fichier." 1 }
    if (-not (Test-Path -LiteralPath $a.Exe) -or (Get-Version $a.Exe) -ne $target) { Stop-Here "la version $target n'est pas en place dans $($a.Dir)." 1 }
    if (-not (Test-Path -LiteralPath (Join-Path $a.Dir 'resources\server\center.jar'))) { Stop-Here 'installation incomplète (serveur absent) : relancer ce fichier.' 1 }
    if ($hadDriver -and -not (Test-Path -LiteralPath $driver)) { Write-Host '  ATTENTION : pilote Mifare (mwrf32.dll) absent, le recopier depuis le kit.' -ForegroundColor Yellow }
    Write-Host "  version $target installée : $($a.Dir)"
}
if (-not $auto) { Start-Process -FilePath $todo[0].Exe }
if (-not $local) { Remove-Item -LiteralPath $setup -Force -ErrorAction SilentlyContinue }
Stop-Here "Mise à jour terminée : LCT $target." 0
