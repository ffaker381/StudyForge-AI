# Run from repository root, after bench and faults. Dedicated empty test database only.
$ErrorActionPreference='Stop'
$root=(Get-Location).Path
node -e "require('./evaluation/faults/lab.cjs').sql(`"CREATE DATABASE sfm13tests CHARACTER SET utf8mb4; GRANT ALL ON sfm13tests.* TO 'studyforge'@'%'`")"
if ($LASTEXITCODE) {throw 'Test database setup failed'}
$cfg=ConvertFrom-StringData (Get-Content .local/m13cold/.env -Raw)
$env:QDRANT_URL='http://127.0.0.1:16433'
$env:REDIS_PORT=$cfg.REDIS_PORT
$env:MINIO_ENDPOINT='http://127.0.0.1:19190'
$env:SF_TEST_TRANSPORT='rocket'
$env:SF_TEST_QDRANT='true'
$env:SF_TEST_URL="jdbc:mysql://127.0.0.1:13318/sfm13tests?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true"
$env:SF_TEST_USER=$cfg.MYSQL_USER
$env:SF_TEST_PASSWORD=$cfg.MYSQL_PASSWORD
$env:SF_TEST_JSON_TYPE='JSON'
$env:SF_TEST_MINIO='true'
$env:SF_TEST_NAMESPACE='StudyForgeM13Tests'
$env:SF_TEST_PREFIX='sf_m13tests_'
$env:MINIO_BUCKET='studyforge-m13-tests'
function Read-SuiteReport {
    Get-ChildItem target/surefire-reports -Filter TEST*.xml | Sort-Object Name | ForEach-Object {
        $s=([xml](Get-Content -LiteralPath $_.FullName -Raw -Encoding utf8)).testsuite
        [ordered]@{suite=$s.name;tests=[int]$s.tests;failures=[int]$s.failures;errors=[int]$s.errors;skipped=[int]$s.skipped}
    }
}
Push-Location .local/m13cold/server
try {
    $h2=@(Read-SuiteReport)
    mvn -ntp -B clean verify *> "$root/.local/m13-mysql.log"
    if ($LASTEXITCODE) {throw 'Maven failed'}
    $mysql=@(Read-SuiteReport)
    [ordered]@{h2=$h2;mysql=$mysql}|ConvertTo-Json -Depth 5|Set-Content "$root/evaluation/faults/runs/checks.json" -Encoding utf8NoBOM
} finally {Pop-Location}
