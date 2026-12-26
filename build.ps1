param([string]$Jdk=$env:JAVA_HOME, [string]$Sdk=$env:ANDROID_HOME)
$ErrorActionPreference='Stop'
$env:JAVA_HOME=$Jdk
$bt=Join-Path $Sdk 'build-tools\36.0.0'
$platform=Join-Path $Sdk 'platforms\android-36\android.jar'
function run($exe) { & $exe @args; if ($LASTEXITCODE -ne 0) {throw "$exe exited $LASTEXITCODE"} }
Push-Location $PSScriptRoot
try {
  $work="out\run-$([Guid]::NewGuid().ToString('N').Substring(0,8))"
  New-Item -ItemType Directory -Path "$work\classes","$work\dex","$work\test" | Out-Null
  run "$Jdk\bin\javac.exe" --release 8 -encoding UTF-8 -d "$work\test" src\KeyStream.java src\TorchTiming.java src\Recovery.java test\Replay.java test\TorchTest.java test\RecoveryTest.java
  run "$Jdk\bin\java.exe" -cp "$work\test" local.snaprelay.Replay
  run "$Jdk\bin\java.exe" -cp "$work\test" local.snaprelay.TorchTest
  run "$Jdk\bin\java.exe" -cp "$work\test" local.snaprelay.RecoveryTest
  $sources=@('Actions','KeyStream','Listener','MainActivity','SearchActivity','ShotActivity','ShotService','Torch','TorchTiming','Recovery','ReconnectActivity') | ForEach-Object { "src\$_.java" }
  run "$Jdk\bin\javac.exe" --release 8 -encoding UTF-8 -classpath $platform -d "$work\classes" @sources
  run "$Jdk\bin\jar.exe" cf "$work\app.jar" -C "$work\classes" .
  run "$bt\d8.bat" --release --min-api 34 --lib $platform --output "$work\dex" "$work\app.jar"
  run "$bt\aapt2.exe" compile --dir res -o "$work\res.zip"
  run "$bt\aapt2.exe" link -I $platform --manifest AndroidManifest.xml -o "$work\app.apk" "$work\res.zip"
  run "$Jdk\bin\jar.exe" uf "$work\app.apk" -C "$work\dex" classes.dex
  run "$bt\zipalign.exe" -p 4 "$work\app.apk" "$work\aligned.apk"
  $key='out\local.p12'
  $pass='out\local.pass'
  if (!(Test-Path $key)) {
    if (!(Test-Path $pass)) {
      $secret=[Guid]::NewGuid().ToString('N')+[Guid]::NewGuid().ToString('N')
      Set-Content $pass -Encoding ascii -Value $secret
    }
    run "$Jdk\bin\keytool.exe" -genkeypair -keystore $key '-storepass:file' $pass -alias relay -dname 'CN=Snap Relay local build' -keyalg RSA -keysize 3072 -validity 7300
  }
  run "$bt\apksigner.bat" sign --ks $key --ks-pass "file:$pass" --ks-key-alias relay --out out\SnapRelay.apk "$work\aligned.apk"
  run "$bt\apksigner.bat" verify --verbose --print-certs out\SnapRelay.apk
  run "$bt\aapt.exe" dump permissions out\SnapRelay.apk
  Get-FileHash out\SnapRelay.apk
} finally { Pop-Location }
