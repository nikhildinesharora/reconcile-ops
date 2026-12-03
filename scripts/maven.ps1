param([Parameter(ValueFromRemainingArguments=$true)][string[]]$MavenArgs)
$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$root = Split-Path -Parent $PSScriptRoot
$version = '3.9.11'
$toolRoot = Join-Path $root '.tools'
$mavenHome = Join-Path $toolRoot "apache-maven-$version"
$mvn = Join-Path $mavenHome 'bin\mvn.cmd'
if (-not (Test-Path -LiteralPath $mvn)) {
    New-Item -ItemType Directory -Force -Path $toolRoot | Out-Null
    $zip = Join-Path $toolRoot "apache-maven-$version-bin.zip"
    $url = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$version/apache-maven-$version-bin.zip"
    Invoke-WebRequest -Uri $url -OutFile $zip -UseBasicParsing
    $expected = (Invoke-WebRequest -Uri "$url.sha512" -UseBasicParsing).Content.Trim().Split(' ')[0]
    if ((Get-FileHash -LiteralPath $zip -Algorithm SHA512).Hash -ne $expected) { throw 'Maven archive checksum mismatch.' }
    Expand-Archive -LiteralPath $zip -DestinationPath $toolRoot -Force
}
& $mvn @MavenArgs
exit $LASTEXITCODE
