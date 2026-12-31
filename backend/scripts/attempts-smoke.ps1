param([string]$Base='http://127.0.0.1:18080/api/v1',[Parameter(Mandatory)][string]$AdminEmail,[Parameter(Mandatory)][string]$AdminPassword)
$ErrorActionPreference='Stop'
$suffix=[guid]::NewGuid().ToString('N').Substring(0,10)
function Request($Method,$Path,$Body,$Token,$Expected){
    $headers=@{};if($Token){$headers.Authorization="Bearer $Token"}
    $options=@{Method=$Method;Uri="$Base$Path";Headers=$headers;NoProxy=$true;SkipHttpErrorCheck=$true;TimeoutSec=20}
    if($null -ne $Body){$options.ContentType='application/json';$options.Body=$Body|ConvertTo-Json -Depth 12 -Compress}
    $response=Invoke-WebRequest @options
    if($response.StatusCode -ne $Expected){throw "$Method $Path expected $Expected got $($response.StatusCode): $($response.Content)"}
    if($response.Content){return $response.Content|ConvertFrom-Json}
}
function New-User($name,$email=''){
    if(!$email){$email="$name-$suffix@example.invalid"}
    $password='Test-'+[guid]::NewGuid().ToString('N')
    $account=Request POST '/auth/register' @{handle="${name}_$suffix";email=$email;password=$password} '' 201
    $session=Request POST '/auth/login' @{email=$email;password=$password} '' 200
    @{id=$account.id;email=$email;token=$session.accessToken}
}
$admin=Request POST '/auth/login' @{email=$AdminEmail;password=$AdminPassword} '' 200
$maker=New-User 'contest_maker'; $other=New-User 'other_maker';$outsider=New-User 'outsider'
Request PUT "/admin/users/$($maker.id)/contest-maker" @{enabled=$true} $admin.accessToken 200|Out-Null
Request PUT "/admin/users/$($other.id)/contest-maker" @{enabled=$true} $admin.accessToken 200|Out-Null
$private=Request POST '/question-bank' @{slug="private-mcq-$suffix";questionType='MCQ';statementMd='Select answer';mcqOptions=@('A','B');correctOptions=@(0);visibility='PRIVATE'} $maker.token 201
Request POST "/question-bank/$($private.id)/publish" @{} $maker.token 200|Out-Null
$participants=@();foreach($index in 1..21){$participants+=New-User "seat_$index"}
$start=[datetime]::UtcNow.AddSeconds(25);$end=$start.AddMinutes(20)
$body=@{slug="private-contest-$suffix";title='Private Assessment';startsAt=$start.ToString('o');endsAt=$end.ToString('o');attemptDurationSeconds=600;maxParticipants=25;questions=@(@{problemId=$private.id;points=10})}
$contest=Request POST '/assessment-contests' $body $maker.token 201
$id=$contest.id
$secondBody=$body.Clone();$secondBody.slug="second-contest-$suffix";$secondBody.title='Independent contest'
$second=Request POST '/assessment-contests' $secondBody $maker.token 201
Request POST "/assessment-contests/$($second.id)/invitations" @{recipients=@(@{userId=$outsider.id})} $maker.token 200|Out-Null
Request POST "/assessment-contests/$($second.id)/publish" @{} $maker.token 200|Out-Null
$secondInvite=@(Request GET '/invitations' $null $outsider.token 200)|Where-Object id -eq $second.id
Request POST "/invitations/$($secondInvite.invitation_id)/accept" @{} $outsider.token 200|Out-Null
Request GET "/assessment-contests/$id" $null $other.token 404|Out-Null
Request PUT "/assessment-contests/$id" $body $other.token 404|Out-Null
Request GET "/contests/$id" $null '' 404|Out-Null
Request POST "/contests/$id/register" @{} $outsider.token 409|Out-Null
$newEmail="new-invite-$suffix@example.invalid"
$csv="email,user_id,name`n$($participants[0].email.ToUpperInvariant()),,`"Test, User`"`n$($participants[0].email),,Duplicate`ninvalid,,Bad`n$newEmail,,Unregistered"
$preview=Request POST "/assessment-contests/$id/invitations/preview" @{csv=$csv} $maker.token 200
if($preview.successful -ne 2 -or $preview.failed -ne 2){throw 'CSV preview did not identify duplicate and invalid records'}
Request POST "/assessment-contests/$id/invitations" @{csv=$csv} $other.token 404|Out-Null
$import=Request POST "/assessment-contests/$id/invitations" @{csv=$csv} $maker.token 200
$newToken=($import.rows|Where-Object email -eq $newEmail).invitationToken
if(!$newToken){throw 'Unregistered recipient did not receive a token'}
$rest=@($participants[1..20]|ForEach-Object{@{userId=$_.id}})
$more=Request POST "/assessment-contests/$id/invitations" @{recipients=$rest} $maker.token 200
if($more.successful -ne 20){throw 'User ID invitation import failed'}
Request POST "/assessment-contests/$id/publish" @{} $maker.token 200|Out-Null
Request PUT "/assessment-contests/$id" $body $maker.token 409|Out-Null
Request POST '/invitations/redeem' @{token=$newToken} $outsider.token 404|Out-Null
$newUser=New-User 'invited_new' $newEmail
Request POST '/invitations/redeem' @{token=$newToken} $newUser.token 200|Out-Null
foreach($participant in $participants){
    $invite=@(Request GET '/invitations' $null $participant.token 200)|Where-Object id -eq $id
    Request POST "/invitations/$($invite.invitation_id)/accept" @{} $participant.token 200|Out-Null
}
Request GET "/contests/$id/problems" $null $outsider.token 403|Out-Null
Request POST "/attempts/$id/start" @{} $outsider.token 404|Out-Null
while([datetime]::UtcNow -lt $start.AddMilliseconds(250)){Start-Sleep -Milliseconds 300}
$starts=@($participants|ForEach-Object -Parallel {
    $headers=@{Authorization="Bearer $($_.token)"};$uri="$using:Base/attempts/$using:id/start"
    $response=Invoke-WebRequest -Method Post -Uri $uri -Headers $headers -ContentType 'application/json' -Body '{"consent":true}' -NoProxy -SkipHttpErrorCheck -TimeoutSec 20
    [pscustomobject]@{participant=$_;statusCode=$response.StatusCode;attempt=($response.Content|ConvertFrom-Json)}
} -ThrottleLimit 21)
if(@($starts|Where-Object statusCode -ne 200).Count -gt 0){throw 'Concurrent start returned an unexpected error'}
$active=@($starts|Where-Object {$_.attempt.status -eq 'ACTIVE'});$waiting=@($starts|Where-Object {$_.attempt.status -eq 'WAITING'})
if($active.Count -ne 20 -or $waiting.Count -ne 1){throw "Seat limit failed: $($active.Count) active; $($waiting.Count) waiting"}
$independent=Request POST "/attempts/$($second.id)/start" @{consent=$true} $outsider.token 200
if($independent.status -ne 'ACTIVE'){throw 'One full contest blocked another contest'}
$total=Request GET '/admin/settings/active-contestants' $null $admin.accessToken 200
if($total.active -lt 21){throw 'Expected more than 20 global active participants'}
$first=$active[0].participant
$same=Request POST "/attempts/$id/start" @{} $first.token 200
if($same.attemptId -ne $active[0].attempt.attemptId){throw 'Reconnect allocated a duplicate attempt'}
$questions=@(Request GET "/contests/$id/problems" $null $first.token 200)
if($questions.Count -ne 1 -or $questions[0].id -ne $private.id -or $questions[0].PSObject.Properties.Name -contains 'mcq_correct_options'){throw 'Private problem snapshot or answer secrecy failed'}
$answer=Request POST "/problems/mcq/private-mcq-$suffix/answer" @{selectedOptions=@(0);contestId=$id;problemId=$private.id} $first.token 200
if(!$answer.accepted -or $answer.PSObject.Properties.Name -contains 'correct'){throw 'Private assessment gave away correctness'}
Request POST "/attempts/$id/finish" @{} $first.token 200|Out-Null
Request POST "/problems/mcq/private-mcq-$suffix/answer" @{selectedOptions=@(0);contestId=$id;problemId=$private.id} $first.token 403|Out-Null
$promoted=Request POST "/attempts/$id/start" @{consent=$true} $waiting[0].participant.token 200
if($promoted.status -ne 'ACTIVE'){throw 'A released seat was not reusable'}
foreach($participant in $participants){Request POST "/attempts/$id/finish" @{} $participant.token 200|Out-Null}
Request POST "/attempts/$($second.id)/finish" @{} $outsider.token 200|Out-Null
$status=Request GET '/admin/settings/active-contestants' $null $admin.accessToken 200
if($status.active -ne 0){throw 'Seats leaked after final submission'}
Request GET "/invitations/results/$id" $null $first.token 404|Out-Null
Write-Output 'PASS private contest ownership, CSV preview and import, restricted token redemption, private access, immutable publication, 20 simultaneous seats in one contest plus an independent second contest, reconnect, explicit finish and release, and answer secrecy'
