# Etat de Windows autour du lecteur de cartes (lecture seule, aucun reglage modifie). Resultat en JSON sur la sortie standard.
# Lance par sw/hw/ReaderDiagnostic.java. Argument « rapide » : sans l'historique de Windows (message immediat a l'ecran).
$quick = $args -contains 'rapide'
$ErrorActionPreference = 'SilentlyContinue'
$ProgressPreference = 'SilentlyContinue'
[Console]::OutputEncoding = New-Object Text.UTF8Encoding $false

function Svc($n) {
    $s = Get-Service $n
    if (-not $s) { return $null }
    @{ status = "$($s.Status)"; start = "$($s.StartType)"; acl = (((& sc.exe sdshow $n) -join '').Trim()) }
}
# Valeurs d'une cle de registre et de ses sous-cles : "chemin\nom" = valeur
function Reg($path) {
    $out = @{}
    if (Test-Path $path) {
        foreach ($k in @(Get-Item $path) + @(Get-ChildItem $path -Recurse)) {
            foreach ($v in $k.GetValueNames()) { $out[($k.Name -replace '^HKEY_LOCAL_MACHINE\\', '') + '\' + $v] = "$($k.GetValue($v))" }
        }
    }
    $out
}
function Who($sid) { if (-not $sid) { return '' }; try { $sid.Translate([Security.Principal.NTAccount]).Value } catch { "$sid" } }

$cls = 'HKLM:\SYSTEM\CurrentControlSet\Control\Class\{50dd5230-ba8a-11d1-bf5d-0000f805f530}'
$c = Get-ItemProperty $cls
$sec = (Get-ItemProperty "$cls\Properties").Security
if (-not $sec) { $sec = $c.Security }

# Appareils branches, par pnputil (Get-PnpDevice prend plusieurs secondes) : blocs separes par une ligne vide, textes dans la
# langue de Windows ; seuls l'identifiant et le code « 22 (0x16) » sont lus. Code 0 = pret, 22 = desactive, 28 = sans pilote.
$devices = @()
$list = ((& pnputil.exe /enum-devices /connected /class SmartCardReader) -join "`n") -split "`n\s*`n"
$list += ((& pnputil.exe /enum-devices /connected) -join "`n") -split "`n\s*`n" | Where-Object { $_ -like '*USB\VID_072F*' }
$seen = @{}
foreach ($block in $list) {
    if ($block -notmatch '(?m):\s+([A-Za-z0-9_]+\\\S.*)$') { continue }
    $id = $Matches[1].Trim()
    if ($seen[$id]) { continue }
    $seen[$id] = $true
    $r = Get-ItemProperty -LiteralPath "HKLM:\SYSTEM\CurrentControlSet\Enum\$id"
    $reader = "$($r.ClassGUID)" -eq '{50dd5230-ba8a-11d1-bf5d-0000f805f530}'
    $code = 0
    if ($block -match '(\d+)\s*\(0x[0-9A-Fa-f]+\)') { $code = [int]$Matches[1] }
    elseif ([int]$r.ConfigFlags -band 1) { $code = 22 }
    elseif (-not $r.ClassGUID) { $code = 28 }
    $name = if ($r.FriendlyName) { $r.FriendlyName } else { $r.DeviceDesc }
    $devices += @{ name = ("$name" -replace '^@.*;', ''); id = $id; code = $code; cls = $(if ($reader) { 'SmartCardReader' } else { '' })
        filters = ((@($r.UpperFilters) + @($r.LowerFilters) | Where-Object { $_ }) -join ',') }
}
# Lecteurs ACS deja branches un jour sur ce PC, meme absents aujourd'hui
$known = @(Get-ChildItem 'HKLM:\SYSTEM\CurrentControlSet\Enum\USB' | Where-Object { $_.PSChildName -like 'VID_072F*' } | ForEach-Object { $_.PSChildName })

$changes = @(); $installed = @(); $pnp = @(); $other = @()
if (-not $quick) {
# Lecteurs de badges Hikvision (DS-K1F...) : vus par Windows comme un simple appareil USB, inutilisables par le logiciel
foreach ($id in @(Get-ChildItem 'HKLM:\SYSTEM\CurrentControlSet\Enum\USB\VID_0483&PID_5750' | ForEach-Object { "USB\VID_0483&PID_5750\$($_.PSChildName)" })) {
    if (-not (Get-PnpDevice -InstanceId $id -PresentOnly)) { continue }
    $n = "$((Get-PnpDeviceProperty -InstanceId $id -KeyName 'DEVPKEY_Device_BusReportedDeviceDesc').Data)"
    if ($n -like 'DS-K*') { $other += @{ name = "Hikvision $n" } }
}
$since = (Get-Date).AddDays(-60)
$changes = @(Get-WinEvent -FilterHashtable @{ LogName = 'System'; Id = 7040; StartTime = $since } -MaxEvents 400 |
    Where-Object { "$($_.Properties[3].Value)" -in 'SCardSvr', 'ScDeviceEnum', 'CertPropSvc' } | Select-Object -First 10 | ForEach-Object {
    @{ at = $_.TimeCreated.ToString('dd/MM/yyyy HH:mm'); service = "$($_.Properties[3].Value)"; from = "$($_.Properties[1].Value)"; to = "$($_.Properties[2].Value)"; by = (Who $_.UserId) }
})
$installed = @(Get-WinEvent -FilterHashtable @{ LogName = 'System'; Id = 7045; StartTime = $since } -MaxEvents 8 | ForEach-Object {
    @{ at = $_.TimeCreated.ToString('dd/MM/yyyy HH:mm'); name = "$($_.Properties[0].Value)"; file = "$($_.Properties[1].Value)"; by = (Who $_.UserId) }
})
$pnp = @(Get-WinEvent -FilterHashtable @{ LogName = 'Microsoft-Windows-Kernel-PnP/Configuration'; StartTime = $since } -MaxEvents 1500 |
    Where-Object { $_.Id -in 411, 420, 430, 441, 442 -and "$($_.Properties[0].Value)" -like '*VID_072F*' } | Select-Object -First 6 | ForEach-Object {
    @{ at = $_.TimeCreated.ToString('dd/MM/yyyy HH:mm'); id = $_.Id; device = "$($_.Properties[0].Value)" }
})
}

$users = if ($quick) { @() } else { @(& tasklist.exe /m winscard.dll /fo csv /nh | Where-Object { $_ -match '^"' } | ConvertFrom-Csv -Header name, procid, mods | ForEach-Object { @{ name = $_.name; pid = $_.procid } }) }
$me = [Security.Principal.WindowsIdentity]::GetCurrent()

@{
    scard = (Svc 'SCardSvr'); enum = (Svc 'ScDeviceEnum'); certprop = (Svc 'CertPropSvc')
    devices = $devices; known = $known
    policies = (Reg 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\DeviceInstall') + (Reg 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\RemovableStorageDevices')
    scpnp = "$((Get-ItemProperty 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\ScPnP').EnableScPnP)"
    classSecurity = $(if ($sec -is [byte[]]) { [Convert]::ToBase64String($sec) } else { "$sec" })
    classFilters = ((@($c.UpperFilters) + @($c.LowerFilters) | Where-Object { $_ }) -join ',')
    remote = "$env:SESSIONNAME" -like 'RDP-*'
    admin = (New-Object Security.Principal.WindowsPrincipal $me).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    account = $me.Name
    winscard = $users
    serviceChanges = $changes; installed = $installed; other = @($other); pnp = $pnp
} | ConvertTo-Json -Depth 5 -Compress
