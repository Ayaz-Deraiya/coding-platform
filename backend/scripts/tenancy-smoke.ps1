param(
    [Parameter(Mandatory)] [string] $AdminEmail,
    [Parameter(Mandatory)] [string] $AdminPassword,
    [string] $Base = 'http://127.0.0.1:18080/api/v1',
    [switch] $QuestionBank
)
$ErrorActionPreference = 'Stop'
$suffix = ([guid]::NewGuid().ToString('N')).Substring(0, 10)

function Request($Method, $Path, $Body, $Token, $Expected) {
    $headers = @{}
    if ($Token) { $headers['Authorization'] = "Bearer $Token" }
    $options = @{ Method=$Method; Uri="$Base$Path"; Headers=$headers; SkipHttpErrorCheck=$true; NoProxy=$true; TimeoutSec=10 }
    if ($null -ne $Body) { $options.ContentType='application/json'; $options.Body=($Body | ConvertTo-Json -Depth 8 -Compress) }
    $response = Invoke-WebRequest @options
    if ($response.StatusCode -ne $Expected) { throw "$Method $Path expected $Expected but got $($response.StatusCode): $($response.Content)" }
    if ($response.Content) { return $response.Content | ConvertFrom-Json }
}
function New-Contestant($Name) {
    $email = "$Name-$suffix@example.invalid"
    $password = 'Test-' + [guid]::NewGuid().ToString('N')
    $registered = Request POST '/auth/register' @{ handle="${Name}_$suffix"; email=$email; password=$password; roles=@('SUPER_ADMIN') } '' 201
    $session = Request POST '/auth/login' @{ email=$email; password=$password } '' 200
    if ($session.user.roles -contains 'SUPER_ADMIN' -or $session.user.roles -contains 'PERSONAL_CONTEST_MAKER') { throw 'Registration escalated privileges' }
    return @{ id=$registered.id; email=$email; password=$password; token=$session.accessToken }
}

$admin = Request POST '/auth/login' @{ email=$AdminEmail; password=$AdminPassword } '' 200
if ($admin.user.roles -notcontains 'SUPER_ADMIN') { throw 'Bootstrap account is missing Super Admin role' }
$a = New-Contestant 'maker_a'
$b = New-Contestant 'maker_b'
$c = New-Contestant 'ordinary'

Request PUT "/admin/users/$($a.id)/contest-maker" @{ enabled=$true } $a.token 403 | Out-Null
Request GET '/admin/users' $null $a.token 403 | Out-Null
Request GET '/contest-makers/me' $null $a.token 403 | Out-Null
Request GET '/admin/audit' $null $a.token 403 | Out-Null
Request PUT "/admin/users/$($a.id)/contest-maker" @{ enabled=$true } $admin.accessToken 200 | Out-Null
Request PUT "/admin/users/$($b.id)/contest-maker" @{ enabled=$true } $admin.accessToken 200 | Out-Null
$workspaceA = Request GET '/contest-makers/me' $null $a.token 200
$workspaceB = Request GET '/contest-makers/me' $null $b.token 200
if ($workspaceA.workspaceId -eq $workspaceB.workspaceId) { throw 'Workspace identifiers are not independent' }
Request PUT "/admin/users/$($a.id)/contest-maker" @{ enabled=$true } $admin.accessToken 200 | Out-Null
$repeatWorkspace = Request GET '/contest-makers/me' $null $a.token 200
if ($workspaceA.workspaceId -ne $repeatWorkspace.workspaceId) { throw 'Duplicate grant replaced workspace' }

Request POST '/problems' @{ slug="forbidden-$suffix"; statementMd='Unauthorized' } $a.token 403 | Out-Null
Request GET '/problems/admin' $null $a.token 403 | Out-Null
Request GET '/contests/admin' $null $a.token 403 | Out-Null
Request PUT "/admin/users/$($c.id)/contest-maker" @{ enabled=$true } $a.token 403 | Out-Null

$public = Request POST '/problems' @{ slug="legacy-public-$suffix"; statementMd='Example'; questionType='MCQ'; mcqOptions=@('A','B'); correctOptions=@(0) } $admin.accessToken 201
Request POST "/problems/$($public.id)/publish" @{} $admin.accessToken 200 | Out-Null
$catalog = Request GET '/problems/mcq' $null '' 200
if ($catalog.id -notcontains $public.id) { throw 'Legacy public catalog was broken' }
$detail = Request GET "/problems/$($public.id)" $null '' 200
if ($detail.PSObject.Properties.Name -contains 'mcq_correct_options') { throw 'Correct options were exposed' }
Request POST "/problems/mcq/legacy-public-$suffix/answer" @{ selectedOptions=@(0) } $c.token 200 | Out-Null

Request PUT "/admin/users/$($a.id)/contest-maker" @{ enabled=$false } $admin.accessToken 200 | Out-Null
Request GET '/contest-makers/me' $null $a.token 403 | Out-Null
Request PUT "/admin/users/$($a.id)/contest-maker" @{ enabled=$true } $admin.accessToken 200 | Out-Null
$restored = Request GET '/contest-makers/me' $null $a.token 200
if ($restored.workspaceId -ne $workspaceA.workspaceId) { throw 'Restoring permissions lost workspace' }

Request PUT "/admin/users/$($a.id)/status" @{ enabled=$false } $admin.accessToken 200 | Out-Null
Request GET '/contest-makers/me' $null $a.token 401 | Out-Null
Request POST '/auth/login' @{ email=$a.email; password=$a.password } '' 401 | Out-Null
Request PUT "/admin/users/$($a.id)/status" @{ enabled=$true } $admin.accessToken 200 | Out-Null
Request GET '/contest-makers/me' $null $a.token 200 | Out-Null
Request PUT "/admin/users/$($admin.user.id)/status" @{ enabled=$false } $admin.accessToken 403 | Out-Null
Request PUT "/admin/users/$($admin.user.id)/contest-maker" @{ enabled=$true } $admin.accessToken 403 | Out-Null
$audit = Request GET '/admin/audit?limit=100' $null $admin.accessToken 200
foreach ($action in @('CONTEST_MAKER_GRANTED','CONTEST_MAKER_REVOKED','USER_SUSPENDED','USER_ENABLED')) {
    if ($audit.action -notcontains $action) { throw "Missing audit event $action" }
}
Write-Output 'PASS registration role protection, separate workspaces, immediate grants/revocations/suspension, Super Admin protection, audit, and public MCQ compatibility'

if ($QuestionBank) {
    $privateSlug = "private-$suffix"
    $question = @{ slug=$privateSlug; statementMd='Private question'; questionType='MCQ'; mcqOptions=@('A','B'); correctOptions=@(1); visibility='PRIVATE' }
    Request POST '/question-bank' $question $c.token 403 | Out-Null
    $publicAttempt = $question.Clone(); $publicAttempt.visibility='PUBLIC'
    Request POST '/question-bank' $publicAttempt $a.token 400 | Out-Null
    $privateA = Request POST '/question-bank' $question $a.token 201
    $privateB = Request POST '/question-bank' $question $b.token 201
    if ($privateA.id -eq $privateB.id) { throw 'Tenant question IDs are not separate' }
    Request POST "/question-bank/$($privateA.id)/publish" @{} $a.token 200 | Out-Null
    $own = Request GET '/question-bank' $null $a.token 200
    if ($own.id -notcontains $privateA.id -or $own.id -contains $privateB.id) { throw 'Private catalog is not isolated' }
    Request GET "/question-bank/$($privateA.id)" $null $b.token 404 | Out-Null
    Request PUT "/question-bank/$($privateA.id)" $question $b.token 404 | Out-Null
    Request POST "/question-bank/$($privateA.id)/publish" @{} $b.token 404 | Out-Null
    Request DELETE "/question-bank/$($privateA.id)" $null $b.token 404 | Out-Null
    Request GET "/problems/admin/$($privateA.id)" $null $admin.accessToken 404 | Out-Null
    Request GET "/problems/$($privateA.id)" $null '' 404 | Out-Null
    Request GET "/problems/mcq/$privateSlug" $null '' 404 | Out-Null
    $visible = Request GET '/problems' $null '' 200
    if ($visible.id -contains $privateA.id) { throw 'Private question leaked into public catalog' }
    $detail = Request GET "/question-bank/$($privateA.id)" $null $a.token 200
    $question.statementMd='Updated private question'
    $edited = Request PUT "/question-bank/$($privateA.id)" $question $a.token 200
    if ($edited.revisionId -eq $detail.revision_id) { throw 'Editing did not create a new revision' }
    $updated = Request GET "/question-bank/$($privateA.id)" $null $a.token 200
    if ($updated.statement_md -ne $question.statementMd -or $updated.status -ne 'PUBLISHED') { throw 'Published question revision did not update' }

    $bundle = Request POST '/question-bank/test-bundles' @{ tests=@(@{ input='1'; expected='1' }) } $a.token 201
    $code = @{ slug="coding-$suffix"; statementMd='Echo input'; questionType='CODING'; visibility='PRIVATE'; bundleId=$bundle.id }
    Request POST '/question-bank' $code $b.token 400 | Out-Null
    $coding = Request POST '/question-bank' $code $a.token 201
    Request POST "/question-bank/$($coding.id)/publish" @{} $a.token 200 | Out-Null
    $platformCode = $code.Clone(); $platformCode.visibility='PUBLIC'
    Request POST '/problems' $platformCode $admin.accessToken 400 | Out-Null
    Request DELETE "/question-bank/$($privateA.id)" $null $a.token 204 | Out-Null
    Request GET "/question-bank/$($privateA.id)" $null $a.token 404 | Out-Null
    Request GET "/question-bank/$($privateB.id)" $null $b.token 200 | Out-Null
    Write-Output 'PASS private catalog, same-slug tenant independence, cross-tenant ID and bundle authorization, immutable revision update, public exclusion, and removal'
}
