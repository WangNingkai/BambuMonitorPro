param([switch]$SkipBuild)
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
if (-not $SkipBuild) {
    & .\gradlew.bat :app:checkPanel :app:assembleRelease
    if ($LASTEXITCODE) {throw 'Build failed'}
}
$sdk=$env:ANDROID_HOME
if (-not $sdk) {
    $sdk=((Get-Content local.properties | Where-Object {$_.StartsWith('sdk.dir=')}) -replace '^sdk.dir=','').Replace('\:',':').Replace('\\','\')
}
$tools=Join-Path $sdk 'build-tools\36.0.0'
$private=Join-Path $PSScriptRoot '.private'
New-Item -Force -ItemType Directory $private | Out-Null
$store=Join-Path $private 'panel.p12'
$file=Join-Path $private 'password.txt'
$apk=Join-Path $PSScriptRoot 'BambuMonitorPro-1.4.38.apk'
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
    & "$tools\apksigner.bat" sign --ks $store --ks-pass env:PANEL_SIGN_PASSWORD --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false --out $apk app\build\outputs\apk\release\app-release-unsigned.apk
    if($LASTEXITCODE){throw 'Signing failed'}
    & "$tools\apksigner.bat" verify --verbose $apk
    if($LASTEXITCODE){throw 'Verification failed'}
    & "$tools\zipalign.exe" -c -P 16 4 $apk
    if($LASTEXITCODE){throw 'Alignment failed'}
    Get-FileHash -Algorithm SHA256 $apk
} finally {
    $env:PANEL_SIGN_PASSWORD=$null
}
