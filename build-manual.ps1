param([Parameter(Mandatory=$true)][string]$XposedJar,[Parameter(Mandatory=$true)][string]$Keystore)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$p=$PSScriptRoot
New-Item -ItemType Directory -Force "$p/classes","$p/dex","$p/build" | Out-Null
& javac -source 8 -target 8 -cp "$env:ANDROID_HOME\platforms\android-34\android.jar;$XposedJar" -d "$p/classes" (Get-ChildItem "$p/app/src/main/java/com/leowood/gmsfastpairdiagnostics/*.java").FullName
& jar cf "$p/classes.jar" -C "$p/classes" .
& "$env:ANDROID_HOME\build-tools\34.0.0\d8.bat" --lib $env:ANDROID_HOME\platforms\android-34\android.jar --output "$p/dex" "$p/classes.jar"
& "$env:ANDROID_HOME\build-tools\34.0.0\aapt.exe" package -f -M "$p/app/src/main/AndroidManifest.xml" -I $env:ANDROID_HOME\platforms\android-34\android.jar -A "$p/app/src/main/assets" -F "$p/unsigned.apk"
Copy-Item "$p/dex/classes.dex" "$p/classes.dex" -Force
Push-Location $p
& jar uf unsigned.apk classes.dex
Pop-Location
& "$env:ANDROID_HOME\build-tools\34.0.0\apksigner.bat" sign --ks $Keystore --ks-pass "env:PIAGGIO_KEYSTORE_PASSWORD" --out "$p/build/piaggio-map-fix-1.8.apk" "$p/unsigned.apk"
& "$env:ANDROID_HOME\build-tools\34.0.0\apksigner.bat" verify "$p/build/piaggio-map-fix-1.8.apk"



