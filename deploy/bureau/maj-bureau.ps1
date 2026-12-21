# Mise a jour d'un POSTE DE BUREAU LTStation (lance par METTRE-A-JOUR.bat, en administrateur).
#  1. ferme LTStation (fenetre et serveur cache) pour tous les utilisateurs du PC ;
#  2. remplace le serveur (center.bin -> center.jar) dans chaque installation trouvee (Program Files et profils) ;
#  3. ajoute les cles des cartes dans le profil de CHAQUE utilisateur qui utilise LTStation sur ce PC ;
#  4. regle le lecteur de cartes : service Cartes a puce automatique, Carte a puce Plug and Play desactive.
# Aucun mot de passe ni aucune cle n'est affiche.
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$log = Join-Path $here 'maj-bureau.log'
Start-Transcript -Path $log -Append | Out-Null

function Step($t) { Write-Host ''; Write-Host "== $t" -ForegroundColor Cyan }
function Fail($t) {
    Write-Host ''; Write-Host "ERREUR : $t" -ForegroundColor Red
    Write-Host 'Envoyez le fichier maj-bureau.log (dans ce dossier) au fournisseur.'
    Stop-Transcript | Out-Null; exit 1
}

$src = Join-Path $here 'center.bin'
if (-not (Test-Path $src -PathType Leaf)) { Fail 'center.bin absent de ce dossier (il doit etre un FICHIER, pas un dossier).' }
$size = (Get-Item $src).Length
if ($size -lt 50MB) { Fail "center.bin incomplet ($([math]::Round($size/1MB)) Mo au lieu d'environ 85 Mo) : recopiez-le." }

# ---------------------------------------------------------------- 1. Fermer LTStation
Step 'Fermeture de LTStation'
Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.Path -like '*\LTStation Station\*' } | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Seconds 3
if (Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.Path -like '*\LTStation Station\*' }) {
    Fail 'LTStation est encore ouvert : fermez-le dans toutes les sessions Windows, puis relancez.'
}
Write-Host '  LTStation ferme'

# ---------------------------------------------------------------- 2. Serveur
Step 'Mise a jour du serveur (center.jar)'
$targets = @()
foreach ($root in @("$env:ProgramFiles\LTStation Station", "${env:ProgramFiles(x86)}\LTStation Station")) {
    if ($root -and (Test-Path (Join-Path $root 'resources\server'))) { $targets += (Join-Path $root 'resources\server\center.jar') }
}
foreach ($u in Get-ChildItem 'C:\Users' -Directory -ErrorAction SilentlyContinue) {
    $p = Join-Path $u.FullName 'AppData\Local\Programs\LTStation Station\resources\server'
    if (Test-Path $p) { $targets += (Join-Path $p 'center.jar') }
}
if ($targets.Count -eq 0) { Fail 'LTStation n''est pas installe sur ce PC : utilisez d''abord le kit des postes de bureau.' }
foreach ($t in $targets) {
    if (Test-Path $t -PathType Container) { Remove-Item $t -Recurse -Force }
    Copy-Item $src $t -Force
    if ((Get-Item $t).Length -ne $size) { Fail "copie incomplete vers $t" }
    Write-Host "  installe : $t ($([math]::Round($size/1MB)) Mo)"
}

# ---------------------------------------------------------------- 3. Cles des cartes
Step 'Cles des cartes (chaque utilisateur du PC)'
$keysFile = Join-Path $here 'cles-station.properties'
if (-not (Test-Path $keysFile)) {
    Write-Host '  cles-station.properties absent : etape ignoree' -ForegroundColor Yellow
} else {
    $keys = @(Get-Content -LiteralPath $keysFile -Encoding UTF8 | Where-Object { $_ -match '^\s*[A-Za-z]+\s*=' })
    $utf8 = New-Object Text.UTF8Encoding $false
    $n = 0
    foreach ($props in Get-ChildItem 'C:\Users\*\AppData\Roaming\LTStation Station\data\station\StationSoftware.properties' -File -ErrorAction SilentlyContinue) {
        $lines = New-Object 'System.Collections.Generic.List[string]'
        foreach ($l in (Get-Content -LiteralPath $props.FullName -Encoding UTF8)) { $lines.Add($l) }
        foreach ($k in $keys) {
            $name = ($k -split '=', 2)[0].Trim(); $i = -1
            for ($j = 0; $j -lt $lines.Count; $j++) { if ($lines[$j] -match ('^\s*' + [regex]::Escape($name) + '\s*[=:]')) { $i = $j; break } }
            if ($i -ge 0) { $lines[$i] = $k } else { $lines.Add($k) }
        }
        [IO.File]::WriteAllLines($props.FullName, $lines.ToArray(), $utf8)
        Write-Host "  cles ajoutees : $($props.FullName)"
        $n++
    }
    if ($n -eq 0) { Write-Host '  aucun profil LTStation trouve (aucun utilisateur n''a encore lance LTStation)' -ForegroundColor Yellow }

    # Cles des cartes pour TOUT le PC (tous les utilisateurs Windows, y compris ceux qui n'ont pas encore lance LTStation) :
    # %ProgramData%\LTStation Station\cles-station.properties, lisible par les utilisateurs, modifiable par les administrateurs seulement
    $mk = Join-Path $env:ProgramData 'LTStation Station'
    New-Item -ItemType Directory -Force -Path $mk | Out-Null
    Copy-Item -LiteralPath $keysFile (Join-Path $mk 'cles-station.properties') -Force
    icacls (Join-Path $mk 'cles-station.properties') /inheritance:r /grant:r '*S-1-5-18:F' '*S-1-5-32-544:F' '*S-1-5-32-545:R' | Out-Null
    Write-Host '  cles des cartes installees pour tous les utilisateurs du PC'

}

# ---------------------------------------------------------------- 4. Lecteur de cartes
Step 'Lecteur de cartes'
try {
    New-Item -Path 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\ScPnP' -Force | Out-Null
    Set-ItemProperty -Path 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\ScPnP' -Name EnableScPnP -Value 0 -Type DWord
    Set-Service SCardSvr -StartupType Automatic
    Restart-Service SCardSvr -Force -ErrorAction SilentlyContinue
    Write-Host '  service Cartes a puce : automatique ; Plug and Play des cartes : desactive'
} catch { Write-Host "  reglage du lecteur non modifie : $($_.Exception.Message)" -ForegroundColor Yellow }
$rd = @(Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue | Where-Object { $_.FriendlyName -match 'ACR1281|ACS' })
if ($rd.Count -eq 0) { Write-Host '  lecteur ACS non branche : le brancher avant de lancer LTStation.' -ForegroundColor Yellow }
elseif (@($rd | Where-Object { $_.Status -ne 'OK' }).Count -gt 0) { Write-Host '  lecteur ACS SANS PILOTE : installer le pilote ACS (ACR1281U, PC/SC Driver).' -ForegroundColor Yellow }
else { Write-Host '  lecteur ACS pret' }

Step 'Termine'
Write-Host 'Mise a jour terminee. Lancez LTStation avec l''icone du bureau.' -ForegroundColor Green
Write-Host 'Pensez a supprimer ce dossier du PC (il contient les cles des cartes).'
Stop-Transcript | Out-Null
exit 0
