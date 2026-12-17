# Run from repository root with PowerShell 7, on a host with the test ports free.
$ErrorActionPreference='Stop'
$root=(Get-Location).Path
$dest=Join-Path $root '.local/m13cold'
if ((Test-Path $dest) -or (docker ps -aq --filter 'label=com.docker.compose.project=sfm13') -or
    (docker volume ls -q --filter 'label=com.docker.compose.project=sfm13')) { throw 'Use a fresh test workspace and unused sfm13 project' }
if (Get-NetTCPConnection -State Listen | Where-Object {$_.LocalPort -in (9876,10909,10911,13318,16433,16479,19107,19109,19118,19190,19191,19192)}) {throw 'Dedicated test ports required'}
New-Item -ItemType Directory $dest | Out-Null
$files=git -c core.quotepath=false ls-files -co --exclude-standard
if ($LASTEXITCODE) {throw 'git inventory failed'}
foreach ($name in ($files | Sort-Object -Unique)) {
    $target=Join-Path $dest $name
    New-Item -ItemType Directory -Force (Split-Path $target) | Out-Null
    Copy-Item -LiteralPath $name -Destination $target
}
@"
MYSQL_DATABASE=studyforge
MYSQL_USER=studyforge
MYSQL_PASSWORD=$([guid]::NewGuid().ToString('N'))
MYSQL_ROOT_PASSWORD=$([guid]::NewGuid().ToString('N'))
MINIO_ROOT_USER=studyforge
MINIO_ROOT_PASSWORD=$([guid]::NewGuid().ToString('N'))
METRICS_TOKEN=$([guid]::NewGuid().ToString('N'))
MYSQL_PORT=13318
REDIS_PORT=16479
QDRANT_PORT=16433
MINIO_PORT=19190
MINIO_CONSOLE_PORT=19191
REDIS_IMAGE=redis:7-alpine
MINIO_IMAGE=minio/minio:RELEASE.2024-06-13T22-53-53Z
ROCKETMQ_IMAGE=apache/rocketmq:5.2.0
"@ | Set-Content "$dest/.env" -Encoding utf8NoBOM
Push-Location $dest
try {
    docker compose -p sfm13 up -d
    if ($LASTEXITCODE) {throw 'Compose failed'}
    Set-Location server
    mvn -ntp -B clean verify *> "$root/.local/m13-h2.log"
    if ($LASTEXITCODE) {throw 'Maven failed'}
    Set-Location ../client
    npm.cmd ci --prefer-offline *> "$root/.local/m13-client.log"
    if ($LASTEXITCODE) {throw 'npm ci failed'}
    npm.cmd run build *>> "$root/.local/m13-client.log"
    if ($LASTEXITCODE) {throw 'client build failed'}
} finally {Pop-Location}
