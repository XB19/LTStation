# A lancer UNE FOIS sur le PC de la station (clic droit > Executer avec PowerShell, en administrateur),
# APRES site-acces-bureaux.ps1 : ouvre la base aux postes de bureau du reseau interne de l'entreprise (reseaux routes),
# sans Tailscale, avec connexions CHIFFREES (SSL) obligatoires :
#   - certificat server.crt / server.key (fournis a cote de ce script) installe dans PostgreSQL, SSL active ;
#   - pg_hba.conf : "hostssl" pour le reseau des bureaux (une connexion non chiffree est refusee) ;
#   - pare-feu : port 5432 ouvert au reseau des bureaux seulement ;
#   - redemarrage du service PostgreSQL (la station ne doit pas vendre pendant ces quelques secondes) ;
#     si PostgreSQL ne redemarre pas, la configuration precedente est remise automatiquement.
# Le compte ltstation_bureau et son mot de passe (ACCES-BUREAUX.txt) ne changent pas.
$ErrorActionPreference = 'Stop'
$Role = 'ltstation_bureau'
$Station = '10.32.204.30'
$Bureaux = '10.32.0.0/16'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path

function Fail($t) { Write-Host "ERREUR : $t" -ForegroundColor Red; Read-Host 'Entree pour fermer'; exit 1 }

if (-not ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Fail 'lancer ce script en administrateur.'
}
$bin = Get-ChildItem "$env:ProgramFiles\PostgreSQL\*\bin\psql.exe" -ErrorAction SilentlyContinue | Sort-Object FullName | Select-Object -Last 1
if (-not $bin) { Fail 'PostgreSQL introuvable sur ce PC.' }
$data = Join-Path (Split-Path (Split-Path $bin.FullName)) 'data'
$hba = Join-Path $data 'pg_hba.conf'
$auto = Join-Path $data 'postgresql.auto.conf'
$service = Get-Service 'postgresql*' | Select-Object -First 1
if (-not $service) { Fail 'service PostgreSQL introuvable.' }
if (-not (Select-String -Path $hba -SimpleMatch $Role -Quiet)) { Fail 'lancer d''abord site-acces-bureaux.ps1 (compte des bureaux absent).' }
foreach ($f in 'server.crt', 'server.key') {
    if (-not (Test-Path (Join-Path $here $f))) { Fail "fichier $f absent a cote de ce script." }
}

$mine = (Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue).IPAddress
Write-Host ''
Write-Host "Adresse de la station      : $Station" -ForegroundColor Cyan
Write-Host "Reseau des bureaux autorise : $Bureaux (connexions chiffrees seulement)" -ForegroundColor Cyan
if ($mine -notcontains $Station) {
    Write-Host "ATTENTION : ce PC n'a pas l'adresse $Station (adresses : $($mine -join ', '))." -ForegroundColor Yellow
}
$ok = Read-Host 'Continuer ? (O/N)'
if ($ok -notmatch '^[oOyY]') { Fail 'annule, rien n''a ete modifie.' }

# ---------------------------------------------------------------- sauvegardes
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
Copy-Item $hba "$hba.avant-ssl-$stamp" -Force
Copy-Item $auto "$auto.avant-ssl-$stamp" -Force
foreach ($f in 'server.crt', 'server.key') {
    $dst = Join-Path $data $f
    if (Test-Path $dst) { Copy-Item $dst "$dst.avant-ssl-$stamp" -Force }
}

function Restore {
    Copy-Item "$hba.avant-ssl-$stamp" $hba -Force
    Copy-Item "$auto.avant-ssl-$stamp" $auto -Force
    try { Restart-Service $service.Name -Force } catch { }
}

# ---------------------------------------------------------------- certificat et SSL
Copy-Item (Join-Path $here 'server.crt') (Join-Path $data 'server.crt') -Force
Copy-Item (Join-Path $here 'server.key') (Join-Path $data 'server.key') -Force
$conf = Get-Content $auto
$conf = $conf | Where-Object { $_ -notmatch '^\s*(ssl|ssl_cert_file|ssl_key_file|listen_addresses)\s*=' }
$conf += "listen_addresses = '*'"
$conf += "ssl = 'on'"
$conf += "ssl_cert_file = 'server.crt'"
$conf += "ssl_key_file = 'server.key'"
Set-Content -Path $auto -Value $conf -Encoding ascii

# ---------------------------------------------------------------- pg_hba : bureaux en SSL seulement
$lines = Get-Content $hba
# Anciennes lignes non chiffrees pour le compte des bureaux sur un reseau 10.x : desactivees
$lines = $lines | ForEach-Object { if ($_ -match "^\s*host\s+\S+\s+$Role\s+10\.") { "# (remplace par hostssl) $_" } else { $_ } }
$line = "hostssl    center,station    $Role    $Bureaux    scram-sha-256"
if ($lines -notcontains $line) {
    $lines += ''
    $lines += '# LTStation : postes de bureau du reseau interne, connexions chiffrees (SSL) seulement'
    $lines += $line
}
Set-Content -Path $hba -Value $lines -Encoding ascii

# ---------------------------------------------------------------- pare-feu
$rule = "LTStation PostgreSQL (bureaux $Bureaux)"
if (-not (Get-NetFirewallRule -DisplayName $rule -ErrorAction SilentlyContinue)) {
    New-NetFirewallRule -DisplayName $rule -Direction Inbound -Protocol TCP -LocalPort 5432 -RemoteAddress $Bureaux -Action Allow | Out-Null
}

# ---------------------------------------------------------------- redemarrage et controle
Write-Host "  redemarrage du service $($service.Name)..."
try { Restart-Service $service.Name -Force } catch { }
Start-Sleep -Seconds 3
$svc = Get-Service $service.Name
$listen = Get-NetTCPConnection -LocalPort 5432 -State Listen -ErrorAction SilentlyContinue
if ($svc.Status -ne 'Running' -or -not $listen) {
    Write-Host 'PostgreSQL ne redemarre pas avec SSL : configuration precedente remise.' -ForegroundColor Yellow
    Restore
    Fail ("SSL non active. Envoyer au fournisseur le dernier fichier du dossier " + (Join-Path $data 'log'))
}

$out = Join-Path ([Environment]::GetFolderPath('Desktop')) 'ACCES-BUREAUX-RESEAU-INTERNE.txt'
@"
ACCES DES POSTES DE BUREAU PAR LE RESEAU INTERNE (SSL) - CONFIDENTIEL
====================================================================
Pour un PC de bureau du reseau interne $Bureaux (sans Tailscale) :
pendant INSTALLER-BUREAU.bat, donner :

Adresse de la station : $Station
Mot de passe          : le meme que dans ACCES-BUREAUX.txt

Les connexions sont chiffrees (SSL) ; une connexion non chiffree est refusee.
Tailscale reste possible pour les bureaux hors du reseau interne.
"@ | Set-Content -Path $out -Encoding UTF8
Write-Host ''
Write-Host "Termine. Adresse a donner aux bureaux : $Station (voir $out)" -ForegroundColor Green
Read-Host 'Entree pour fermer'
