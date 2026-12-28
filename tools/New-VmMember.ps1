param([Parameter(Mandatory)][string]$Username, [Parameter(Mandatory)][string]$Department, [switch]$Admin)
$ErrorActionPreference = 'Stop'
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    & mvn.cmd -q -ntp dependency:build-classpath "-Dmdep.outputFile=target/vm-classpath.txt" "-DincludeScope=runtime"
    if ($LASTEXITCODE -ne 0) {throw 'Cannot resolve the application classpath.'}
    $libs = ((Get-Content -LiteralPath 'target/vm-classpath.txt' -Raw).Trim() -split ';' |
        Where-Object { $_ -match '\\(postgresql|spring-security-crypto|spring-jcl)-[0-9][^\\]*\.jar$' }) -join ';'
    if (!$libs) {throw 'Missing VM dependencies.'}
    $provisionArgs = @($Username, $Department)
    if ($Admin) { $provisionArgs += '--admin' }
    & java.exe --class-path $libs tools/CreateVmMember.java @provisionArgs
    if ($LASTEXITCODE -ne 0) {throw 'Account was not provisioned.'}
} finally {
    Pop-Location
}
