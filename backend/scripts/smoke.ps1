param([switch]$LeaveJobQueued, [string]$Base='http://localhost:8080/api/v1',
      [string]$AdminEmail, [string]$AdminPassword)
$ErrorActionPreference = 'Stop'
$compose = docker compose config --format json | ConvertFrom-Json
$settings = $compose.services.api.environment
if ($AdminEmail) { $settings.ADMIN_EMAIL = $AdminEmail }
if ($AdminPassword) { $settings.ADMIN_PASSWORD = $AdminPassword }
$suffix = ([guid]::NewGuid().ToString('N')).Substring(0, 10)
function PostJson($path, $body, $headers = @{}) {
    try { Invoke-RestMethod -NoProxy -Method Post -Uri "$base$path" -ContentType 'application/json' -Headers $headers -Body ($body | ConvertTo-Json -Depth 10) }
    catch {
        if ($path -like '*/revisions') { throw "$path : $($_.Exception.Message) body=$(($body | ConvertTo-Json -Depth 10 -Compress))" }
        throw "$path : $($_.Exception.Message)"
    }
}
$health = Invoke-RestMethod -NoProxy "$($base -replace '/api/v1$','')/actuator/health"
if ($health.status -ne 'UP') { throw 'Health check failed' }
$admin = PostJson '/auth/login' @{ email = $settings.ADMIN_EMAIL; password = $settings.ADMIN_PASSWORD }
$adminHeader = @{ Authorization = "Bearer $($admin.accessToken)" }
$draft = PostJson '/problems' @{ slug = "smoke-$suffix"; statementMd = 'Read two integers and print their sum.' } $adminHeader
$bundle = PostJson '/admin/test-bundles' @{ tests = @(@{ input = "2 3`n"; expected = "5`n" }) } $adminHeader
$revision = PostJson "/problems/$($draft.id)/revisions" @{ statementMd = 'Read two integers and print their sum.'; bundleId = $bundle.id } $adminHeader
$published = PostJson "/problems/$($draft.id)/publish" @{} $adminHeader
$start = (Get-Date).ToUniversalTime().AddMinutes(5)
$end = $start.AddHours(1)
$contest = PostJson '/contests' @{ slug = "smoke-contest-$suffix"; startsAt = $start.ToString('o'); endsAt = $end.ToString('o'); format = 'ICPC' } $adminHeader
$bound = PostJson "/contests/$($contest.id)/problems" @{ problemId = $draft.id; position = 1; points = 100 } $adminHeader
$scheduled = PostJson "/contests/$($contest.id)/schedule" @{} $adminHeader
$password = 'Smoke-' + [guid]::NewGuid().ToString('N')
$email = "smoke-$suffix@example.invalid"
$registered = PostJson '/auth/register' @{ handle = "smoke_$suffix"; email = $email; password = $password }
$participant = PostJson '/auth/login' @{ email = $email; password = $password }
$participantHeader = @{ Authorization = "Bearer $($participant.accessToken)" }
$join = PostJson "/contests/$($contest.id)/register" @{} $participantHeader
$participantHeader['Idempotency-Key'] = [guid]::NewGuid().ToString()
$submission = PostJson '/submissions' @{ contestId = $null; problemId = $draft.id; languageProfile = 'python3'; sourceCode = 'a,b=map(int,input().split());print(a+b)' } $participantHeader
$repeat = PostJson '/submissions' @{ contestId = $null; problemId = $draft.id; languageProfile = 'python3'; sourceCode = 'a,b=map(int,input().split());print(a+b)' } $participantHeader
if ($repeat.submissionId -ne $submission.submissionId) { throw 'Idempotency failed' }
if ($LeaveJobQueued) {
    Write-Output "PASS health, auth, authoring, contest and submission queued ($($submission.submissionId))"
    return
}
$workerHeader = @{ 'X-Worker-Token' = $settings.WORKER_SHARED_TOKEN; 'X-Worker-Id' = 'smoke-test' }
$job = PostJson '/internal/jobs/claim' @{} $workerHeader
if ($job.submissionId -ne $submission.submissionId) { throw 'Claimed unexpected submission' }
$result = PostJson "/internal/jobs/$($job.jobId)/result" @{ leaseToken = $job.leaseToken; verdict = 'INFRA_FAILURE'; passedTests = 0; totalTests = $job.tests.Count; sourceSha256 = $job.sourceSha256; testManifestSha256 = $job.testManifestSha256; workerVersion = 'smoke-test'; cpuMs = 0; wallMs = 0; peakMemoryKiB = 0 } $workerHeader
$duplicateResult = PostJson "/internal/jobs/$($job.jobId)/result" @{ leaseToken = $job.leaseToken; verdict = 'INFRA_FAILURE'; passedTests = 0; totalTests = $job.tests.Count; sourceSha256 = $job.sourceSha256; testManifestSha256 = $job.testManifestSha256; workerVersion = 'smoke-test'; cpuMs = 0; wallMs = 0; peakMemoryKiB = 0 } $workerHeader
$detail = Invoke-RestMethod -NoProxy -Uri "$base/submissions/$($submission.submissionId)" -Headers $participantHeader
if ($detail.state -ne 'FINISHED' -or $detail.verdict -ne 'INFRA_FAILURE') { throw 'Finalization failed' }
Write-Output "PASS health, auth, authoring, contest, submission, lease and finalization ($($submission.submissionId))"
