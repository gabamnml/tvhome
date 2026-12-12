# Run the JVM tests - the pure-Java logic only, no device needed.
#   .\test.ps1
#
# No JUnit (the project carries no third-party code): each test class has a
# main() that throws on the first failure. Only classes with no android.*
# imports can be tested this way; that is why PosterRules exists.
$ErrorActionPreference = 'Stop'

$root = Split-Path $PSScriptRoot -Parent
$out  = Join-Path $root 'build\_test'
Remove-Item $out -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $out | Out-Null

$srcs = @(
    (Join-Path $root 'launcher\java\com\binario\tvhome\PosterRules.java')
) + (Get-ChildItem (Join-Path $root 'launcher\test') -Recurse -Filter *.java |
     Select-Object -ExpandProperty FullName)

& javac -encoding UTF-8 -d $out @srcs
if ($LASTEXITCODE -ne 0) { [Console]::Error.WriteLine('compile failed'); exit 1 }

& java -cp $out com.binario.tvhome.PosterRulesTest
if ($LASTEXITCODE -ne 0) { exit 1 }
