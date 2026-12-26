# Windows x64, JDK 21, Rust and an installed NeoForge 21.1.215 client.
# The checked-in Stonecutter sources must be on Minecraft 1.21.1.
param([Parameter(Mandatory)][string]$VersionJson, [string]$Libraries, [string]$Jdk = $env:JAVA_HOME)
$ErrorActionPreference = 'Stop'
$profileJson = Get-Item $VersionJson
if (!$Libraries) { $Libraries = Join-Path $profileJson.Directory.Parent.Parent.FullName 'libraries' }
$game = Get-Content $profileJson -Raw -Encoding UTF8 | ConvertFrom-Json
if ($game.arguments.game -notcontains '21.1.215' -or $game.arguments.game -notcontains '1.21.1') {
    throw 'Expected a merged Minecraft 1.21.1 / NeoForge 21.1.215 version JSON.'
}
$root = (Get-Item $PSScriptRoot).Parent.Parent.FullName
$shared = "$root\platform\modern\src\main"
$version = (Get-Content "$root\gradle.properties" -Raw | ConvertFrom-StringData)['mod.version']
$build = "$PSScriptRoot\build"
$classes = "$build\classes"
$jar = "$build\keel-$version+1.21.1-neoforge.jar"
if (Test-Path $classes) { Remove-Item -Recurse -Force $classes }
New-Item -Type Directory -Force "$classes\natives\windows-x86_64", "$classes\META-INF" | Out-Null

$neo = "$Libraries\net\neoforged\neoforge\21.1.215\neoforge-21.1.215"
$client = '1.21.1-20240808.144430'
$cp = @("$neo-client.jar", "$neo-universal.jar", "$Libraries\net\minecraft\client\$client\client-$client-srg.jar")
foreach ($lib in $game.libraries) {
    $path = $lib.downloads.artifact.path
    if ($path -and $path.EndsWith('.jar') -and $path -notmatch 'natives-') {
        $cp += Join-Path $Libraries $path
    }
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead("$neo-universal.jar")
try {
    $extras = $zip.Entries | Where-Object FullName -like 'META-INF/jarjar/mixinextras-neoforge-*.jar'
    [IO.Compression.ZipFileExtensions]::ExtractToFile($extras, "$build\mixinextras.jar", $true)
} finally { $zip.Dispose() }
$cp += "$build\mixinextras.jar"
function Compile($release, $sources) {
    $argsFile = "$build\javac.args"
    $lines = @('-classpath', ('"' + (($cp + $classes) -join ';') + '"'))
    $lines += $sources | ForEach-Object { '"' + $_.FullName + '"' }
    [IO.File]::WriteAllLines($argsFile, [string[]]($lines -replace '\\','/'))
    & "$Jdk\bin\javac.exe" -proc:none -encoding UTF-8 --release $release -d $classes "@$argsFile"
    if ($LASTEXITCODE) { throw "Java $release compilation failed" }
}
Compile 8 (Get-ChildItem "$root\java\core\src\main\java", "$root\java\netty\src\main\java" -Recurse -Filter *.java)
Compile 21 (Get-ChildItem "$shared\java", "$PSScriptRoot\src\main\java" -Recurse -Filter *.java |
    Where-Object { $_.Directory.Name -ne 'fabric' -and $_.Name -ne 'ClientLanguageMixin.java' })
& cargo build --release --locked -p keel-jni --manifest-path "$root\native\Cargo.toml"
if ($LASTEXITCODE) { throw 'Native build failed' }
Copy-Item "$root\native\target\release\keel_jni.dll" "$classes\natives\windows-x86_64"
Copy-Item "$shared\resources\assets" $classes -Recurse
Copy-Item "$root\LICENSE" "$classes\LICENSE_keel"
Copy-Item "$root\NOTICE" "$classes\NOTICE_keel"
# NeoForge already includes mod assets in the resource pack.
$mixins = (Get-Content "$shared\resources\keel.mixins.json" -Raw).Replace('${java}', '21') | ConvertFrom-Json
$mixins.client = @($mixins.client | Where-Object { $_ -ne 'ClientLanguageMixin' })
[IO.File]::WriteAllText("$classes\keel.mixins.json", ($mixins | ConvertTo-Json))
$toml = Get-Content "$PSScriptRoot\src\main\resources\META-INF\neoforge.mods.toml" -Raw
[IO.File]::WriteAllText("$classes\META-INF\neoforge.mods.toml", $toml.Replace('${version}', $version))
& "$Jdk\bin\jar.exe" --create --file $jar -C $classes .
if ($LASTEXITCODE) { throw 'Packaging failed' }
Get-Item $jar
