param(
    [Parameter(Mandatory)][string]$GameRoot,
    [string]$JavaHome='C:/Program Files/Java/jdk-17',
    [string]$LibDirectory=(Join-Path $PSScriptRoot '../../lib')
)
$ErrorActionPreference='Stop'
Push-Location -LiteralPath (Join-Path $PSScriptRoot '..')
try {
    $out = 'target/driver-tests'
    New-Item -ItemType Directory -Path $out -Force | Out-Null
    $core = Join-Path $GameRoot 'starsector-core'
    $classpath = @($out, 'target/classes', (Join-Path $core 'lwjgl.jar'))
    foreach ($name in @('starfarer.api.jar', 'lwjgl_util.jar', 'LazyLib.jar', 'log4j-1.2.9.jar', 'json.jar', 'Graphics.jar')) {
        $classpath += Join-Path $LibDirectory $name
    }
    $classpath = $classpath -join ';'
    & (Join-Path $JavaHome 'bin/javac.exe') -encoding UTF-8 -cp $classpath -d $out tests/FilmShieldBatchGLTest.java
    if ($LASTEXITCODE -ne 0) { throw 'Driver test compilation failed' }
    & (Join-Path $JavaHome 'bin/java.exe') "-Djava.library.path=$core/native/windows" -cp $classpath org.moci.filmshield.render.FilmShieldBatchGLTest
    if ($LASTEXITCODE -ne 0) { throw 'Driver checks failed' }
} finally {
    Pop-Location
}
