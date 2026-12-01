param([switch]$RunPostman)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $projectRoot
$runTag = [guid]::NewGuid().ToString('N').Substring(0, 10)
$runDirectory = [IO.Path]::GetFullPath((Join-Path $projectRoot ".run/platform-$runTag"))
if (!$runDirectory.StartsWith($projectRoot.TrimEnd('\') + '\', [StringComparison]::OrdinalIgnoreCase)) { throw 'Invalid test directory.' }
New-Item -ItemType Directory -Path $runDirectory -Force | Out-Null
$ownedProcesses = [Collections.Generic.List[object]]::new()
$ownedContainers = [Collections.Generic.List[string]]::new()
$privateFiles = [Collections.Generic.List[string]]::new()
$postgresName = "healthcare-platform-postgres-$runTag"
$mongoName = "healthcare-platform-mongo-$runTag"
$databasePassword = [guid]::NewGuid().ToString('N')
$mongoPassword = [guid]::NewGuid().ToString('N')
$adminPassword = [guid]::NewGuid().ToString('N')
$accountPassword = [guid]::NewGuid().ToString('N')
$schedulingKey = [guid]::NewGuid().ToString('N')
$clinicalKey = [guid]::NewGuid().ToString('N')
$chatbotKey = [guid]::NewGuid().ToString('N')
$checks = 0

function Save-PrivateConfig([string]$name, [string[]]$lines) {
    $path = Join-Path $runDirectory $name
    $lines | Set-Content -LiteralPath $path -Encoding ascii
    $privateFiles.Add($path)
    return $path
}

function Start-OwnedJava([string]$name, [string[]]$javaArguments) {
    $process = Start-Process -FilePath (Get-Command java).Source -ArgumentList $javaArguments -WorkingDirectory $projectRoot -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $runDirectory "$name.log") -RedirectStandardError (Join-Path $runDirectory "$name-error.log")
    $ownedProcesses.Add($process)
    return $process
}

function Wait-Port([string]$name, $process, [switch]$Provider) {
    $log = Join-Path $runDirectory "$name.log"
    for ($attempt = 0; $attempt -lt 90; $attempt++) {
        if ($process.HasExited) { throw "$name exited before startup. See ignored test logs." }
        if (Test-Path -LiteralPath $log) {
            if ($Provider) {
                $line = Get-Content -LiteralPath $log -TotalCount 1
                if ($line -match '^\d+$') { return [int]$line }
            } else {
                $match = Select-String -LiteralPath $log -Pattern 'Tomcat started on port (\d+)' | Select-Object -Last 1
                if ($match) { return [int]$match.Matches[0].Groups[1].Value }
            }
        }
        Start-Sleep -Seconds 1
    }
    throw "$name did not start."
}

function Raw-Request([string]$url, [string]$method = 'GET', [hashtable]$headers = @{}, $body = $null, [int]$expected = 200, $session = $null) {
    $arguments = @{ Uri=$url; Method=$method; Headers=$headers; UseBasicParsing=$true; TimeoutSec=30 }
    if ($session) { $arguments.WebSession = $session }
    if ($null -ne $body) { $arguments.Body = $body | ConvertTo-Json -Depth 10; $arguments.ContentType = 'application/json' }
    $text = ''
    try {
        $response = Invoke-WebRequest @arguments
        $status = [int]$response.StatusCode
        $text = $response.Content
    } catch {
        if (!$_.Exception.Response) { throw }
        $status = [int]$_.Exception.Response.StatusCode
        $text = $_.ErrorDetails.Message
        if ([string]::IsNullOrWhiteSpace($text)) {
            $reader = [IO.StreamReader]::new($_.Exception.Response.GetResponseStream())
            try { $text = $reader.ReadToEnd() } finally { $reader.Dispose() }
        }
    }
    if ($status -ne $expected) { throw "$method $url expected $expected but received $status." }
    $script:checks++
    if ($text) { return $text | ConvertFrom-Json }
}

function Api([string]$path, [string]$method, [string]$authorization, $body = $null, [int]$expected = 200, [hashtable]$extraHeaders = @{}) {
    $session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    $headers = @{Authorization=$authorization}
    foreach ($key in $extraHeaders.Keys) { $headers[$key] = $extraHeaders[$key] }
    if ($method -ne 'GET') {
        $csrf = Raw-Request "$script:baseUrl/api/auth/csrf" 'GET' $headers $null 200 $session
        $headers[$csrf.headerName] = $csrf.token
    }
    return Raw-Request ($script:baseUrl + $path) $method $headers $body $expected $session
}

function Basic([string]$email, [string]$password) {
    return 'Basic ' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($email + ':' + $password))
}

try {
    foreach ($jar in @('scheduling-service/target/scheduling-service-0.0.1-SNAPSHOT.jar', 'clinical-service/target/clinical-service-0.0.1-SNAPSHOT.jar', 'chatbot-service/target/healthcare-chatbot-0.0.1-SNAPSHOT.jar')) {
        if (!(Test-Path -LiteralPath $jar)) { throw 'Build all modules with .\mvnw.cmd verify before running this script.' }
    }
    $pgEnvironment = Save-PrivateConfig 'postgres.env' @('POSTGRES_USER=healthcare_test','POSTGRES_DB=healthcare_test',"POSTGRES_PASSWORD=$databasePassword")
    docker run --detach --rm --name $postgresName --tmpfs /var/lib/postgresql/data --env-file $pgEnvironment --publish 127.0.0.1::5432 postgres:17 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Temporary PostgreSQL startup failed.' }
    $ownedContainers.Add($postgresName)
    $mongoEnvironment = Save-PrivateConfig 'mongo.env' @('MONGO_INITDB_ROOT_USERNAME=healthcare_test',"MONGO_INITDB_ROOT_PASSWORD=$mongoPassword")
    docker run --detach --rm --name $mongoName --tmpfs /data/db --tmpfs /data/configdb --env-file $mongoEnvironment --publish 127.0.0.1::27017 mongo:8.0 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Temporary MongoDB startup failed.' }
    $ownedContainers.Add($mongoName)
    $postgresReady = $false
    for ($attempt=0; $attempt -lt 60; $attempt++) {
        $ErrorActionPreference = 'Continue'
        docker exec $postgresName pg_isready -U healthcare_test -d healthcare_test *> $null
        $probeExitCode = $LASTEXITCODE
        $ErrorActionPreference = 'Stop'
        if ($probeExitCode -eq 0) { $postgresReady = $true; break }
        Start-Sleep -Seconds 1
    }
    if (!$postgresReady) { throw 'Temporary PostgreSQL did not become ready.' }
    $mongoReady = $false
    for ($attempt=0; $attempt -lt 60; $attempt++) {
        $ErrorActionPreference = 'Continue'
        docker exec $mongoName mongosh --quiet --eval "quit(db.getSiblingDB('admin').auth(process.env.MONGO_INITDB_ROOT_USERNAME, process.env.MONGO_INITDB_ROOT_PASSWORD) ? 0 : 1)" *> $null
        $probeExitCode = $LASTEXITCODE
        $ErrorActionPreference = 'Stop'
        if ($probeExitCode -eq 0) { $mongoReady = $true; break }
        Start-Sleep -Seconds 1
    }
    if (!$mongoReady) { throw 'Temporary MongoDB did not become ready.' }
    $postgresPort = ((docker port $postgresName 5432/tcp) -split ':')[-1].Trim()
    $mongoPort = ((docker port $mongoName 27017/tcp) -split ':')[-1].Trim()
    $provider = Start-OwnedJava 'provider' @('scripts/TestChatProvider.java')
    $providerPort = Wait-Port 'provider' $provider -Provider
    $chatConfig = Save-PrivateConfig 'chatbot.properties' @("chatbot.service-key=$chatbotKey", "chatbot.api-url=http://127.0.0.1:$providerPort/v1", 'chatbot.api-key=test-provider-key', 'chatbot.models.admin=test-admin-model', 'chatbot.models.doctor=test-doctor-model', 'chatbot.models.patient=test-patient-model')
    $chatbot = Start-OwnedJava 'chatbot' @('-jar','chatbot-service/target/healthcare-chatbot-0.0.1-SNAPSHOT.jar','--server.port=0',"--spring.config.additional-location=file:./.run/platform-$runTag/chatbot.properties")
    $chatbotPort = Wait-Port 'chatbot' $chatbot
    $listener = $null
    for ($attempt=0; $attempt -lt 100; $attempt++) {
        $candidate = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,(Get-Random -Minimum 20000 -Maximum 30000))
        $candidate.ExclusiveAddressUse = $true
        try { $candidate.Start(); $listener = $candidate; break }
        catch [Net.Sockets.SocketException] { $candidate.Stop() }
    }
    if (!$listener) { throw 'Could not reserve a clinical test port.' }
    $clinicalPort = $listener.LocalEndpoint.Port
    $listener.Stop()
    $schedulingConfig = Save-PrivateConfig 'scheduling.properties' @("spring.datasource.url=jdbc:postgresql://127.0.0.1:$postgresPort/healthcare_test",'spring.datasource.username=healthcare_test',"spring.datasource.password=$databasePassword", "app.internal.service-key=$schedulingKey", "app.clinical.service-url=http://127.0.0.1:$clinicalPort", "app.clinical.service-key=$clinicalKey",'app.chatbot.mode=remote',"app.chatbot.service-url=http://127.0.0.1:$chatbotPort", "app.chatbot.service-key=$chatbotKey",'app.bootstrap.admin.enabled=true','app.bootstrap.admin.email=admin@platform.test',"app.bootstrap.admin.password=$adminPassword",'logging.level.org.springframework=INFO','logging.level.org.hibernate=WARN')
    $scheduling = Start-OwnedJava 'scheduling' @('-jar','scheduling-service/target/scheduling-service-0.0.1-SNAPSHOT.jar','--server.port=0',"--spring.config.additional-location=file:./.run/platform-$runTag/scheduling.properties")
    $schedulingPort = Wait-Port 'scheduling' $scheduling
    $script:baseUrl = "http://127.0.0.1:$schedulingPort"
    $clinicalConfig = Save-PrivateConfig 'clinical.properties' @("spring.data.mongodb.host=127.0.0.1","spring.data.mongodb.port=$mongoPort",'spring.data.mongodb.database=healthcare_test','spring.data.mongodb.username=healthcare_test',"spring.data.mongodb.password=$mongoPassword",'spring.data.mongodb.authentication-database=admin',"clinical.service-key=$clinicalKey", "clinical.scheduling-url=$script:baseUrl", "clinical.scheduling-key=$schedulingKey",'logging.level.org.springframework=INFO')
    $clinical = Start-OwnedJava 'clinical' @('-jar','clinical-service/target/clinical-service-0.0.1-SNAPSHOT.jar',"--server.port=$clinicalPort", "--spring.config.additional-location=file:./.run/platform-$runTag/clinical.properties")
    Wait-Port 'clinical' $clinical | Out-Null
    Raw-Request "$script:baseUrl/actuator/health" | Out-Null
    Raw-Request "http://127.0.0.1:$clinicalPort/actuator/health" | Out-Null
    Raw-Request "http://127.0.0.1:$chatbotPort/actuator/health" | Out-Null
    $admin = Basic 'admin@platform.test' $adminPassword
    $doctor = Api '/api/doctors' 'POST' $admin @{account=@{email='doctor@platform.test';password=$accountPassword};name='Test doctor';specialty='Test'} 201
    $patient = Api '/api/patients' 'POST' $admin @{account=@{email='patient@platform.test';password=$accountPassword};name='Test patient'} 201
    $other = Api '/api/patients' 'POST' $admin @{account=@{email='other@platform.test';password=$accountPassword};name='Other patient'} 201
    $doctorAuth = Basic 'doctor@platform.test' $accountPassword
    $patientAuth = Basic 'patient@platform.test' $accountPassword
    $otherAuth = Basic 'other@platform.test' $accountPassword
    $slot = Api "/api/doctors/$($doctor.id)/slots" 'POST' $admin @{startTime=[DateTime]::UtcNow.AddDays(2).Date.AddHours(10).ToString('yyyy-MM-ddTHH:mm:ssZ')} 201
    $appointment = Api '/api/appointments' 'POST' $patientAuth @{slotId=$slot.id} 201
    Api '/api/appointments' 'POST' $otherAuth @{slotId=$slot.id} 409 | Out-Null
    $prescriptionBody = @{appointmentId=$appointment.id;medicines=@(@{name='Synthetic medicine';dosage='Synthetic dosage'});notes='Synthetic notes'}
    Api '/api/prescriptions' 'POST' $doctorAuth $prescriptionBody 409 | Out-Null
    Api "/api/appointments/$($appointment.id)/complete" 'PATCH' $doctorAuth | Out-Null
    $prescription = Api '/api/prescriptions' 'POST' $doctorAuth $prescriptionBody 201
    Api "/api/prescriptions/$($prescription.id)" 'GET' $patientAuth | Out-Null
    Api "/api/prescriptions/$($prescription.id)" 'GET' $otherAuth $null 403 @{'X-Actor-Id'=$doctor.account.id;'X-Actor-Role'='DOCTOR';'X-Service-Key'=$clinicalKey} | Out-Null
    Api "/api/prescriptions/$($prescription.id)" 'GET' $admin $null 403 | Out-Null
    $update = @{version=$prescription.version;medicines=$prescriptionBody.medicines;notes='Updated synthetic notes'}
    Api "/api/prescriptions/$($prescription.id)" 'PUT' $doctorAuth $update | Out-Null
    $conflict = Api "/api/prescriptions/$($prescription.id)" 'PUT' $doctorAuth $update 409
    if (!$conflict -or $conflict.path -ne "/api/prescriptions/$($prescription.id)") { throw 'Public clinical error path is missing or incorrect.' }
    $record = Api '/api/medical-records' 'POST' $doctorAuth @{patientId=$patient.id;appointmentId=$appointment.id;medicines=@();notes='Synthetic record';labResults=@()} 201
    Api "/api/medical-records/$($record.id)" 'GET' $patientAuth | Out-Null
    Raw-Request "http://127.0.0.1:$clinicalPort/internal/clinical/prescriptions/me" 'GET' @{'X-Service-Key'='wrong';'X-Actor-Id'=$doctor.account.id} $null 401 | Out-Null
    Raw-Request "$script:baseUrl/internal/clinical-access/profile" 'GET' @{Authorization=$doctorAuth;'X-Actor-Id'=$doctor.account.id} $null 401 | Out-Null
    foreach ($identity in @(@{auth=$admin;role='ADMIN';model='test-admin-model'},@{auth=$doctorAuth;role='DOCTOR';model='test-doctor-model'},@{auth=$patientAuth;role='PATIENT';model='test-patient-model'})) {
        $reply = Api '/api/chatbot/messages' 'POST' $identity.auth @{message='Explain my workflow.';role='ADMIN';model='untrusted-client-model'}
        if ($reply.role -ne $identity.role -or $reply.model -ne $identity.model -or [string]::IsNullOrWhiteSpace($reply.reply)) { throw 'Chatbot role/model routing failed.' }
    }
    if ($RunPostman) {
        $collection = Join-Path $projectRoot 'postman/Smart-Healthcare.postman_collection.json'
        if (!(Test-Path -LiteralPath $collection)) { throw 'The ignored local Postman export is needed for -RunPostman.' }
        $environment = Save-PrivateConfig 'postman.environment.json' @((@{name='Platform test';values=@(@{key='healthcareAdminEmail';value='admin@platform.test';enabled=$true},@{key='healthcareAdminPassword';value=$adminPassword;enabled=$true})} | ConvertTo-Json -Depth 6))
        $postmanDirectory = (Resolve-Path './postman').Path
        $newmanLog = Join-Path $runDirectory 'newman.log'
        docker run --rm --mount "type=bind,source=$postmanDirectory,target=/etc/newman,readonly" --mount "type=bind,source=$environment,target=/run/environment.json,readonly" postman/newman:alpine run Smart-Healthcare.postman_collection.json -e /run/environment.json --env-var "healthcareBaseUrl=http://host.docker.internal:$schedulingPort" --env-var 'healthcareChatbotAdminModel=test-admin-model' --env-var 'healthcareChatbotDoctorModel=test-doctor-model' --env-var 'healthcareChatbotPatientModel=test-patient-model' --env-var 'healthcareChatbotDelayMs=0' --timeout-request 30000 --color off *> $newmanLog
        if ($LASTEXITCODE -ne 0) { throw "Postman regression failed. See $newmanLog" }
        Get-Content -LiteralPath $newmanLog -Tail 25 | Select-String 'requests|assertions'
    }
    Stop-Process -Id $chatbot.Id
    $chatbot.WaitForExit()
    Api '/api/chatbot/messages' 'POST' $patientAuth @{message='Explain my workflow.'} 503 | Out-Null
    Stop-Process -Id $scheduling.Id
    $scheduling.WaitForExit()
    Raw-Request "http://127.0.0.1:$clinicalPort/internal/clinical/prescriptions/me" 'GET' @{'X-Service-Key'=$clinicalKey;'X-Actor-Id'=$doctor.account.id} $null 503 | Out-Null
    $scheduling = Start-OwnedJava 'scheduling-restart' @('-jar','scheduling-service/target/scheduling-service-0.0.1-SNAPSHOT.jar',"--server.port=$schedulingPort", "--spring.config.additional-location=file:./.run/platform-$runTag/scheduling.properties")
    Wait-Port 'scheduling-restart' $scheduling | Out-Null
    Stop-Process -Id $clinical.Id
    $clinical.WaitForExit()
    Api "/api/prescriptions/$($prescription.id)" 'GET' $patientAuth $null 503 | Out-Null
    Api '/api/doctors' 'GET' $patientAuth | Out-Null
    @{checks=$checks;services=@('scheduling','clinical','chatbot');provider='local test fixture';postman=[bool]$RunPostman;outageBehaviorVerified=$true} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $runDirectory 'verification.json') -Encoding utf8
    Write-Output "Platform verification passed ($checks HTTP checks; test provider, no paid AI calls)."
    Write-Output "Evidence: $runDirectory"
} finally {
    if ($listener) { $listener.Stop() }
    foreach ($process in $ownedProcesses) { if (!$process.HasExited) { Stop-Process -Id $process.Id } }
    foreach ($container in $ownedContainers) { docker stop $container *> $null }
    foreach ($file in $privateFiles) { if (Test-Path -LiteralPath $file) { Remove-Item -LiteralPath $file } }
}
