$ErrorActionPreference = 'Stop'
$version = '3.10.2'
$base = Join-Path $PSScriptRoot '.mvn/wrapper/dists'
$mavenHome = Join-Path $base "apache-maven-$version"
$maven = Join-Path $mavenHome 'bin/mvn.cmd'
if (-not (Test-Path -LiteralPath $maven)) {
    New-Item -ItemType Directory -Path $base -Force | Out-Null
    $zip = Join-Path $base "apache-maven-$version-bin.zip"
    $checksumPath = "$zip.sha512"
    $url = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$version/apache-maven-$version-bin.zip"
    Invoke-WebRequest -Uri $url -OutFile $zip
    Invoke-WebRequest -Uri "$url.sha512" -OutFile $checksumPath
    $expected = ((Get-Content -Raw -LiteralPath $checksumPath) -split '\s+')[0].ToLowerInvariant()
    $actual = (Get-FileHash -Algorithm SHA512 -LiteralPath $zip).Hash.ToLowerInvariant()
    if ($expected -ne $actual) { Remove-Item -LiteralPath $zip,$checksumPath -Force; throw 'Maven distribution SHA-512 verification failed.' }
    Expand-Archive -LiteralPath $zip -DestinationPath $base -Force
    Remove-Item -LiteralPath $zip,$checksumPath -Force
}
& $maven @args
exit $LASTEXITCODE
