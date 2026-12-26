# Windows x64 fallback using a locally installed NeoForge client, JDK 21 and Rust.
# The checked-in Stonecutter sources must be on Minecraft 1.21.1.
param([Parameter(Mandatory)][string]$VersionJson, [string]$Libraries, [string]$Jdk = $env:JAVA_HOME)
$ErrorActionPreference = 'Stop'
$deps = Get-Content "$PSScriptRoot\gradle.properties" -Raw -Encoding UTF8 | ConvertFrom-StringData
$neoVersion = $deps['deps.neoforge']
$profileJson = Get-Item -LiteralPath $VersionJson
if (!$Libraries) { $Libraries = Join-Path $profileJson.Directory.Parent.Parent.FullName 'libraries' }
$game = Get-Content $profileJson -Raw -Encoding UTF8 | ConvertFrom-Json
if ($game.arguments.game -notcontains $neoVersion -or $game.arguments.game -notcontains '1.21.1') {
    throw "Expected a merged Minecraft 1.21.1 / NeoForge $neoVersion version JSON."
}
$modern = (Get-Item $PSScriptRoot).Parent.Parent
$root = $modern.Parent.Parent.FullName
$shared = "$modern\src\main"
$loader = "$modern\src\neoforge"
$mod = Get-Content "$root\gradle.properties" -Raw -Encoding UTF8 | ConvertFrom-StringData
$version = $mod['mod.version']
$build = "$PSScriptRoot\build\local"
$classes = "$build\classes"
$jar = "$build\keel-$version+1.21.1-neoforge.jar"
if (Test-Path $classes) { Remove-Item -Recurse -Force $classes }
New-Item -Type Directory -Force "$classes\META-INF" | Out-Null

$neo = "$Libraries\net\neoforged\neoforge\$neoVersion\neoforge-$neoVersion"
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
function Invoke-KeelJavac($release, $sources) {
    $argsFile = "$build\javac.args"
    $lines = @('-classpath', ('"' + (($cp + $classes) -join ';') + '"'))
    $lines += $sources | ForEach-Object { '"' + $_.FullName + '"' }
    [IO.File]::WriteAllLines($argsFile, [string[]]($lines -replace '\\','/'))
    & "$Jdk\bin\javac.exe" -proc:none -encoding UTF-8 --release $release -d $classes "@$argsFile"
    if ($LASTEXITCODE) { throw "Java $release compilation failed" }
}
# Reuse the packed host library and private XZ decoder without building Minecraft through ModDev.
& "$root\gradlew.bat" -p $root --configure-on-demand '-Pkeel.natives=host' ':java:core:shadowJar'
if ($LASTEXITCODE) { throw 'Native core packaging failed' }
[IO.Compression.ZipFile]::ExtractToDirectory("$root\java\core\build\libs\core-$version-all.jar", $classes)
Invoke-KeelJavac 8 (Get-ChildItem "$root\java\netty\src\main\java" -Recurse -Filter *.java)
Invoke-KeelJavac $deps['deps.java'] (Get-ChildItem "$shared\java", "$loader\java" -Recurse -Filter *.java)
Copy-Item "$shared\resources\assets" $classes -Recurse
& "$Jdk\bin\java.exe" '-Djava.awt.headless=true' "$root\build-logic\tools\RenderIcon.java" "$root\docs\keel.svg" "$classes\assets\keel\icon.png"
if ($LASTEXITCODE) { throw 'Mod icon generation failed' }
Copy-Item "$root\LICENSE" "$classes\LICENSE_keel"
Copy-Item "$root\NOTICE" "$classes\NOTICE_keel"
$mixins = Get-Content "$shared\resources\keel.mixins.json" -Raw -Encoding UTF8
[IO.File]::WriteAllText("$classes\keel.mixins.json", $mixins.Replace('${java}', $deps['deps.java']))
$toml = Get-Content "$loader\resources\META-INF\neoforge.mods.toml" -Raw -Encoding UTF8
foreach ($key in 'id', 'name', 'author', 'description', 'license', 'sources') {
    $toml = $toml.Replace('${' + $key + '}', $mod["mod.$key"])
}
$toml = $toml.Replace('${modVersion}', $version)
$toml = $toml.Replace('${minecraft}', $deps['deps.minecraft_range'])
$toml = $toml.Replace('${loader}', $deps['deps.loader_range'])
[IO.File]::WriteAllText("$classes\META-INF\neoforge.mods.toml", $toml)
& "$Jdk\bin\jar.exe" --create --file $jar -C $classes .
if ($LASTEXITCODE) { throw 'Packaging failed' }
Get-Item $jar
