param([switch]$Compilar)
$ErrorActionPreference = 'Stop'
$raizProyecto = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$archivoPerfil = Join-Path $env:USERPROFILE '.papeleria\bank-render-nueva.properties'
if (-not (Test-Path -LiteralPath $archivoPerfil)) { throw 'No existe el perfil privado bank-render-nueva.properties.' }

# Se cargan los valores en este proceso y sus hijos, incluso si Windows conserva
# variables antiguas de una sesion anterior. No se cambian variables globales.
$env:PAPELERIA_CONFIG_FILE = $archivoPerfil
foreach ($lineaPerfil in Get-Content -LiteralPath $archivoPerfil -Encoding UTF8) {
    if ($lineaPerfil -match '^(PAPELERIA_[A-Z0-9_]+)=(.*)$') {
        [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process')
    }
}
$lineaPerfil = $null
$Matches = $null

$maven = 'C:\Program Files\Apache NetBeans\java\maven\bin\mvn.cmd'
$asadmin = Join-Path $env:USERPROFILE 'GlassFish8_Server\bin\asadmin.bat'
$env:JAVA_HOME = 'C:\Program Files\Apache NetBeans\jdk'
$env:AS_JAVA = $env:JAVA_HOME
$war = Join-Path $raizProyecto 'extra\target\papeleria-api.war'
if ($Compilar -or -not (Test-Path -LiteralPath $war)) {
    Push-Location $raizProyecto
    try {
        & $maven -B -q package
        if ($LASTEXITCODE -ne 0) { throw 'No se pudo compilar el backend.' }
    } finally { Pop-Location }
}
if (-not (Test-Path -LiteralPath $asadmin)) { throw 'No se encontro GlassFish en esta laptop.' }
$dominios = @(& $asadmin list-domains)
if ($LASTEXITCODE -ne 0) { throw 'No se pudo consultar GlassFish.' }
if ($dominios -match '^papeleria2\s+running\b') {
    & $asadmin stop-domain papeleria2
    if ($LASTEXITCODE -ne 0) { throw 'No se pudo detener el dominio papeleria2.' }
}
& $asadmin start-domain papeleria2
if ($LASTEXITCODE -ne 0) { throw 'No se pudo iniciar papeleria2 con la configuracion nueva.' }
& $asadmin --port 9048 deploy --force=true $war
if ($LASTEXITCODE -ne 0) { throw 'No se pudo desplegar el backend.' }
Write-Host 'Backend desplegado en http://localhost:9080/papeleria-api usando el perfil de la nueva base.'
