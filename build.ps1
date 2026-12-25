# Builds the Rust code for each kind of phone, then the APK into dist\.
#   .\build.ps1               release APK
#   .\build.ps1 -NativeOnly   just the Rust libraries
param([switch]$NativeOnly)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$version = [regex]::Match((Get-Content "$root\app\build.gradle.kts" -Raw), 'versionName = "([^"]+)"').Groups[1].Value
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'D:\Android\jdk' }
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = 'D:\Android\sdk' }
if (-not $env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME = 'D:\Android\gradle-home' }
if (-not $env:ANDROID_USER_HOME) { $env:ANDROID_USER_HOME = 'D:\Android\user' }
if (-not $env:CARGO_TARGET_DIR) { $env:CARGO_TARGET_DIR = "$root\core\target" }
$env:PATH = "$env:USERPROFILE\.cargo\bin;$env:PATH"
$bin = "$env:ANDROID_HOME\ndk\30.0.16248370\toolchains\llvm\prebuilt\windows-x86_64\bin"
$api = 28

# Rust target, folder in the APK, clang's name for it
$targets = @(
    @('aarch64-linux-android', 'arm64-v8a', 'aarch64-linux-android'),
    @('armv7-linux-androideabi', 'armeabi-v7a', 'armv7a-linux-androideabi'),
    @('x86_64-linux-android', 'x86_64', 'x86_64-linux-android')
)
$cargo = @('build', '--release', '--lib', '--manifest-path', "$root\core\Cargo.toml")
foreach ($t in $targets) {
    $key = $t[0].ToUpper().Replace('-', '_')
    # clang.exe with --target: the .cmd wrappers break on long command lines.
    Set-Item "env:CARGO_TARGET_${key}_LINKER" "$bin\clang.exe"
    # Phones with 16 KB memory pages need the alignment.
    # The last part keeps the name of whoever builds this out of the app.
    Set-Item "env:CARGO_TARGET_${key}_RUSTFLAGS" "-Clink-arg=--target=$($t[2])$api -Clink-arg=-Wl,-z,max-page-size=16384 --remap-path-prefix=$env:USERPROFILE=home"
    $cargo += '--target', $t[0]
}
& cargo $cargo
if ($LASTEXITCODE) { throw 'The Rust build failed.' }
foreach ($t in $targets) {
    $to = "$root\app\src\main\jniLibs\$($t[1])"
    New-Item -ItemType Directory -Force $to | Out-Null
    Copy-Item "$env:CARGO_TARGET_DIR\$($t[0])\release\libledge_core.so" $to
}
if ($NativeOnly) { return }

& "$root\gradlew.bat" -p $root --console=plain :app:assembleRelease
if ($LASTEXITCODE) { throw 'The app build failed.' }
New-Item -ItemType Directory -Force "$root\dist" | Out-Null
Copy-Item "$root\app\build\outputs\apk\release\app-release.apk" "$root\dist\Ledge-Android-$version.apk"
# Goes with every release: Ledge finds updates by it.
$hash = (Get-FileHash "$root\dist\Ledge-Android-$version.apk" -Algorithm SHA256).Hash.ToLower()
[IO.File]::WriteAllText("$root\dist\update.txt", "version=$version`nsha256=$hash`n")
if (-not (Test-Path "$root\..\ledge-android-key\key.properties")) { Write-Warning 'Built without the Ledge key: only for trying out.' }
Get-Item "$root\dist\Ledge-Android-$version.apk" | Select-Object Name, Length
