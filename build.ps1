param([string]$PaperRoot = (Join-Path $PSScriptRoot 'paper-runtime'))
$ErrorActionPreference = 'Stop'
$javac = 'javac.exe'
$jar = 'jar.exe'
if ($env:JAVA_HOME) {
    $javac = Join-Path $env:JAVA_HOME 'bin/javac.exe'
    $jar = Join-Path $env:JAVA_HOME 'bin/jar.exe'
}
$paperJar = Join-Path $PaperRoot 'versions/26.3/paper-26.3.jar'
$libraries = Join-Path $PaperRoot 'libraries'
if (!(Test-Path -LiteralPath $paperJar -PathType Leaf) -or !(Test-Path -LiteralPath $libraries -PathType Container)) {
    throw "Paper runtime files missing in '$PaperRoot'. See README.md."
}
$cp = $paperJar + ';' + ((Get-ChildItem -LiteralPath $libraries -Recurse -File -Filter *.jar).FullName -join ';')
$classes = Join-Path $PSScriptRoot 'build/classes'
New-Item $classes -ItemType Directory -Force | Out-Null
& $javac --release 25 -encoding UTF-8 -cp $cp -d $classes (Get-ChildItem "$PSScriptRoot/src/main/java" -Recurse -Filter *.java).FullName
if ($LASTEXITCODE -ne 0) { throw 'Compilation failed' }
& $jar --create --file "$PSScriptRoot/build/IMFix-26.3.jar" -C $classes . -C "$PSScriptRoot/src/main/resources" .
if ($LASTEXITCODE -ne 0) { throw 'Packaging failed' }
