param(
    [Parameter(Mandatory)][string]$GameRoot,
    [Parameter(Mandatory)][string]$ReferenceJar,
    [string]$JavaHome='C:/Program Files/Java/jdk-17',
    [string]$LazyLibJars=(Join-Path $GameRoot 'mods/LazyLib/jars')
)
$ErrorActionPreference='Stop'
$root = Split-Path -Parent $PSScriptRoot
$core = Join-Path $GameRoot 'starsector-core'
$out = Join-Path $root 'target/hud-tests'
New-Item -ItemType Directory -Path $out -Force | Out-Null
$original = (Resolve-Path -LiteralPath $ReferenceJar).Path
$current = (Resolve-Path -LiteralPath (Join-Path $root 'jars/FilmShield.jar')).Path
if ($original -eq $current) { throw 'Supply a distinct reference JAR' }
$cp = @($out)
foreach ($name in 'starfarer.api.jar','lwjgl.jar','lwjgl_util.jar','json.jar','log4j-1.2.9.jar') {
    $cp += Join-Path $core $name
}
foreach ($name in 'LazyLib.jar','LazyLib-Kotlin.jar','internal/Kotlin-Runtime.jar') {
    $cp += Join-Path $LazyLibJars $name
}
$cp += Join-Path $root '../lib/Graphics.jar'
$cp = $cp -join ';'
& (Join-Path $JavaHome 'bin/javac.exe') -encoding UTF-8 -cp "$cp;$current" -d $out (Join-Path $PSScriptRoot 'FilmShieldHudGLTest.java')
if ($LASTEXITCODE) { throw 'HUD test compilation failed' }
foreach ($key in 'reference','current') {
    $jar = if ($key -eq 'reference') { $original } else { $current }
    & (Join-Path $JavaHome 'bin/java.exe') "-Djava.library.path=$core/native/windows" -cp "$cp;$jar" FilmShieldHudGLTest $core (Join-Path $out $key)
    if ($LASTEXITCODE) { throw "HUD rendering failed for $key" }
}
foreach ($i in 0..14) {
    $a = Get-FileHash -LiteralPath (Join-Path $out "reference/hud$i.rgba")
    $b = Get-FileHash -LiteralPath (Join-Path $out "current/hud$i.rgba")
    if ($a.Hash -ne $b.Hash) { throw "HUD pixel mismatch in case $i" }
}
Write-Output '15 HUD images matched byte for byte.'
