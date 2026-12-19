$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$javaPath = if ($env:JAVA_HOME -and (Test-Path "$env:JAVA_HOME/bin/java.exe")) {
    "$env:JAVA_HOME/bin/java.exe"
} elseif (Test-Path "$HOME/.jdks/corretto-25.0.3/bin/java.exe") {
    "$HOME/.jdks/corretto-25.0.3/bin/java.exe"
} else { 'java' }
$jar = 'target/github-pmd-1.0.0.jar'
if (!(Test-Path $jar)) { throw 'Run mvn package first.' }
& $javaPath -jar $jar
exit $LASTEXITCODE
