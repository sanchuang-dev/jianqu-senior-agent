param([string]$AndroidRoot='E:/Jianqu-Android-Test',[string]$Emulator='')
$ErrorActionPreference='Stop'
$root=$PSScriptRoot
$work=Join-Path ([System.IO.Path]::GetTempPath()) ('jianqu-auth01-'+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory $work | Out-Null
function Assert-Exit { if($LASTEXITCODE -ne 0){throw "External command failed: $LASTEXITCODE"} }
Push-Location $work
try {
  Copy-Item "$root/generate.mjs","$root/AuthProbe.java","$root/package.json","$root/package-lock.json" .
  npm ci --no-audit --no-fund --ignore-scripts; Assert-Exit
  $jar='nimbus-jose-jwt-10.11.1.jar'
  Invoke-WebRequest -UseBasicParsing "https://repo.maven.apache.org/maven2/com/nimbusds/nimbus-jose-jwt/10.11.1/$jar" -OutFile $jar
  if((Get-FileHash $jar -Algorithm SHA256).Hash -ne 'FFD6A3D4652EF4BC0BC3B688D63124E97A5E67F9DDD24A64F236E3C98F64D7C4'){throw 'Unexpected jar digest'}
  node generate.mjs; Assert-Exit
  $env:JAVA_HOME="$AndroidRoot/runtime/jdk-17.0.20.1-lite"
  $env:Path="$env:JAVA_HOME/bin;$env:Path"
  & "$env:JAVA_HOME/bin/javac.exe" --release 8 -cp $jar AuthProbe.java; Assert-Exit
  & "$env:JAVA_HOME/bin/java.exe" -cp ".;$jar" AuthProbe .; Assert-Exit
  if($Emulator){
    if($Emulator -notmatch '^emulator-[0-9]+$'){throw 'Use an explicitly chosen emulator; this script never targets a physical device'}
    $sdk="$AndroidRoot/sdk"
    New-Item -ItemType Directory dex | Out-Null
    & "$sdk/build-tools/35.0.0/d8.bat" --min-api 30 --lib "$sdk/platforms/android-35/android.jar" --output dex AuthProbe.class $jar; Assert-Exit
    $adb="$sdk/platform-tools/adb.exe"
    $p='/data/local/tmp/jianqu-auth01-'+[Guid]::NewGuid().ToString('N')
    & $adb -s $Emulator shell mkdir $p; Assert-Exit
    try {
      & $adb -s $Emulator push dex/classes.dex "$p/classes.dex"; Assert-Exit
      & $adb -s $Emulator push public.jwk "$p/public.jwk"; Assert-Exit
      & $adb -s $Emulator push vectors.tsv "$p/vectors.tsv"; Assert-Exit
      & $adb -s $Emulator shell "CLASSPATH=$p/classes.dex app_process /system/bin AuthProbe $p"; Assert-Exit
    } finally {
      & $adb -s $Emulator shell rm -f "$p/classes.dex" "$p/public.jwk" "$p/vectors.tsv"
      & $adb -s $Emulator shell rmdir $p
    }
  }
} finally { Pop-Location; Remove-Item -LiteralPath $work -Recurse -Force }

