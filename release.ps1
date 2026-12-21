param([switch]$SkipBuild, [string]$OutputDirectory=$PSScriptRoot)
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
if (-not $SkipBuild) {
    & .\gradlew.bat :app:checkPanel :app:assembleRelease
    if ($LASTEXITCODE) {throw 'Build failed'}
}
# Even with -SkipBuild, sign only a release DEX with its matching R8 mapping.
$releaseDir='app\build\outputs\apk\release'
$unsigned=Join-Path $releaseDir 'app-release-unsigned.apk'
$metadata=Get-Content -Raw (Join-Path $releaseDir 'output-metadata.json') | ConvertFrom-Json
$version=$metadata.elements[0].versionName
if ($metadata.variantName -ne 'release' -or $version -notmatch '^[0-9][0-9A-Za-z.+_-]*$') {
    throw 'Invalid release metadata'
}
$mapping='app\build\outputs\mapping\release\mapping.txt'
$header=Get-Content -LiteralPath $mapping -TotalCount 20
if (($header -join "`n") -notmatch '(?m)^# pg_map_id: ([a-f0-9]+)$') {throw 'Missing R8 mapping ID'}
$mapId=$Matches[1]
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip=[IO.Compression.ZipFile]::OpenRead((Resolve-Path $unsigned).Path)
try {
    $reader=[IO.StreamReader]::new($zip.GetEntry('classes.dex').Open(), [Text.Encoding]::ASCII)
    try {
        if ($reader.ReadToEnd() -notmatch ('~~R8\{[^\x00]*"pg-map-id":"' + $mapId + '"')) {
            throw 'APK and R8 mapping do not match. Rebuild :app:assembleRelease.'
        }
    } finally { $reader.Dispose() }
} finally { $zip.Dispose() }
$sdk=$env:ANDROID_HOME
if (-not $sdk) {
    $sdk=((Get-Content local.properties | Where-Object {$_.StartsWith('sdk.dir=')}) -replace '^sdk.dir=','').Replace('\:',':').Replace('\\','\')
}
$tools=Join-Path $sdk 'build-tools\36.0.0'
$private=Join-Path $PSScriptRoot '.private'
New-Item -Force -ItemType Directory $private | Out-Null
$store=Join-Path $private 'panel.p12'
$file=Join-Path $private 'password.txt'
$apkName="BambuMonitorPro-$version.apk"
New-Item -Force -ItemType Directory $OutputDirectory | Out-Null
$apk=Join-Path $OutputDirectory $apkName
if (!(Test-Path $store) -and !(Test-Path $file)) {
    $bytes=New-Object byte[] 36
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    [Convert]::ToBase64String($bytes) | Set-Content -LiteralPath $file -Encoding ascii
}
try {
    $env:PANEL_SIGN_PASSWORD=(Get-Content -Raw -LiteralPath $file).Trim()
    if (!(Test-Path $store)) {
        & keytool -genkeypair -keystore $store -storetype PKCS12 -alias panel -storepass:env PANEL_SIGN_PASSWORD -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=BambuMonitorPro Local Release'
        if($LASTEXITCODE){throw 'Key generation failed'}
    }
    & "$tools\apksigner.bat" sign --ks $store --ks-pass env:PANEL_SIGN_PASSWORD --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false --out $apk $unsigned
    if($LASTEXITCODE){throw 'Signing failed'}
    & "$tools\apksigner.bat" verify --verbose $apk
    if($LASTEXITCODE){throw 'Verification failed'}
    & "$tools\zipalign.exe" -c -P 16 4 $apk
    if($LASTEXITCODE){throw 'Alignment failed'}
    $hash=Get-FileHash -Algorithm SHA256 $apk
    $archive=Join-Path $private "mappings\$version\$($hash.Hash)"
    New-Item -Force -ItemType Directory $archive | Out-Null
    Copy-Item -LiteralPath $mapping -Destination (Join-Path $archive 'mapping.txt')
    $hash
} finally {
    $env:PANEL_SIGN_PASSWORD=$null
}
