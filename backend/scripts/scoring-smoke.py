"""Verify private scoring, stable option shuffle and partial evaluation with a live worker."""
import argparse
import datetime as dt
import json
import subprocess
import time
import urllib.error
import urllib.request
import uuid


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--base', default='http://127.0.0.1:18080/api/v1')
    parser.add_argument('--admin-email', required=True)
    parser.add_argument('--admin-password', required=True)
    parser.add_argument('--postgres-container', default='bhantar-assessment-final-test-postgres-1')
    args = parser.parse_args()
    suffix = uuid.uuid4().hex[:10]
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def request(method, path, body=None, token=None, expected=200, headers=None):
        headers = dict(headers or {})
        if token:
            headers['Authorization'] = f'Bearer {token}'
        if body is not None:
            headers['Content-Type'] = 'application/json'
        data = json.dumps(body).encode() if body is not None else None
        try:
            response = opener.open(urllib.request.Request(args.base + path, data, headers, method=method), timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            payload = response.read()
            assert response.status == expected, (method, path, response.status, payload[:300])
            return json.loads(payload) if payload else None

    def register(name):
        email = f'{name}-{suffix}@example.invalid'
        password = 'Test-' + uuid.uuid4().hex
        account = request('POST', '/auth/register', {'handle': f'{name}_{suffix}', 'email': email, 'password': password}, expected=201)
        return account['id'], request('POST', '/auth/login', {'email': email, 'password': password})['accessToken']

    admin = request('POST', '/auth/login', {'email': args.admin_email, 'password': args.admin_password})['accessToken']
    maker_id, maker = register('scoring_maker')
    user_id, user = register('scoring_user')
    request('PUT', f'/admin/users/{maker_id}/contest-maker', {'enabled': True}, admin)
    slug = f'scoring-mcq-{suffix}'
    mcq = request('POST', '/question-bank', {'slug': slug, 'statementMd': 'Select the prime number.', 'questionType': 'MCQ', 'visibility': 'PRIVATE', 'mcqOptions': ['4', '7', '8', '9'], 'correctOptions': [1], 'explanation': '7 has exactly two positive divisors.', 'topicTags': ['number theory'], 'positiveMarks': 10, 'negativeMarks': 3}, maker, 201)
    bundle = request('POST', '/question-bank/test-bundles', {'tests': [{'input': '2\n', 'expected': '4\n'}, {'input': '3\n', 'expected': '9\n'}]}, maker, 201)
    coding = request('POST', '/question-bank', {'slug': f'scoring-code-{suffix}', 'statementMd': 'Square the input.', 'questionType': 'CODING', 'visibility': 'PRIVATE', 'bundleId': bundle['id'], 'starterCode': {'python3': 'n = int(input())\n'}, 'topicTags': ['arithmetic'], 'timeLimitMs': 3000, 'memoryLimitMiB': 256, 'partialScoring': True, 'positiveMarks': 21}, maker, 201)
    for problem in (mcq, coding):
        request('POST', f'/question-bank/{problem["id"]}/publish', {}, maker)
    start = dt.datetime.now(dt.timezone.utc) + dt.timedelta(seconds=5)
    contest = request('POST', '/assessment-contests', {'slug': f'scoring-{suffix}', 'title': 'Scoring integration', 'startsAt': start.isoformat(), 'endsAt': (start + dt.timedelta(minutes=10)).isoformat(), 'attemptDurationSeconds': 300, 'maxParticipants': 1, 'randomizeOptions': True, 'questions': [{'problemId': mcq['id'], 'points': 10, 'negativePoints': 3}, {'problemId': coding['id'], 'points': 21, 'partialScoring': True}]}, maker, 201)['id']
    request('POST', f'/assessment-contests/{contest}/invitations', {'recipients': [{'userId': user_id}]}, maker)
    request('POST', f'/assessment-contests/{contest}/publish', {}, maker)
    invitation = next(item for item in request('GET', '/invitations', token=user) if item['id'] == contest)
    request('POST', f'/invitations/{invitation["invitation_id"]}/accept', {}, user)
    while dt.datetime.now(dt.timezone.utc) < start + dt.timedelta(milliseconds=300):
        time.sleep(.2)
    attempt = request('POST', f'/attempts/{contest}/start', {'consent': True}, user)
    # Advance the lease timestamp on this synthetic attempt to exercise a missed heartbeat without a 90-second wait.
    subprocess.run(['docker', 'exec', args.postgres_container, 'psql', '-U', 'contest', '-d', 'contest', '-v', 'ON_ERROR_STOP=1', '-c', f"UPDATE active_seat_leases SET lease_until=now()-interval '1 second' WHERE attempt_id='{attempt['attemptId']}'"], check=True, capture_output=True)
    assert request('GET', f'/attempts/{contest}', token=user)['status'] == 'RECONNECT'
    request('GET', f'/contests/{contest}/problems', token=user, expected=403)
    recovered = request('POST', f'/attempts/{contest}/start', {}, user)
    assert recovered['attemptId'] == attempt['attemptId'] and recovered['expiresAt'] == attempt['expiresAt']
    problems = request('GET', f'/contests/{contest}/problems', token=user)
    assert problems == request('GET', f'/contests/{contest}/problems', token=user)
    displayed = json.loads(next(p for p in problems if p['id'] == mcq['id'])['mcq_options'])
    code = next(p for p in problems if p['id'] == coding['id'])
    assert json.loads(code['starter_code'])['python3'].startswith('n =')
    assert json.loads(code['limits_json']) == {'timeLimitMs': 3000, 'memoryLimitMiB': 256}
    answer_path = f'/problems/mcq/{slug}/answer'
    for value, points in [('8', -3), ('7', 10), ('8', -3)]:
        receipt = request('POST', answer_path, {'contestId': contest, 'problemId': mcq['id'], 'selectedOptions': [displayed.index(value)]}, user)
        assert receipt == {'accepted': True}
        assert request('GET', f'/analytics/contests/{contest}/participants', token=maker)[0]['total_marks'] == points
    submission = request('POST', '/submissions', {'contestId': contest, 'problemId': coding['id'], 'languageProfile': 'python3', 'sourceCode': 'n = int(input())\nprint(9 if n == 3 else 0)\n'}, user, 202, {'Idempotency-Key': str(uuid.uuid4())})['submissionId']
    for _ in range(80):
        result = request('GET', f'/submissions/{submission}', token=user)
        if result['state'] == 'FINISHED':
            break
        time.sleep(.5)
    assert result['verdict'] == 'WRONG_ANSWER' and result['passed_tests'] == 1 and result['total_tests'] == 2, result
    scores = request('GET', f'/analytics/contests/{contest}/participants', token=maker)[0]
    assert scores['total_marks'] == 7 and scores['dsa_marks'] == 10 and scores['mcq_marks'] == -3, scores
    request('GET', f'/invitations/results/{contest}', token=user, expected=404)
    request('POST', f'/attempts/{contest}/finish', {}, user)
    subprocess.run(['docker', 'exec', args.postgres_container, 'psql', '-U', 'contest', '-d', 'contest', '-v', 'ON_ERROR_STOP=1', '-c', f"UPDATE contests SET status='ENDED' WHERE id='{contest}'"], check=True, capture_output=True)
    request('POST', f'/assessment-contests/{contest}/release-results', {}, maker)
    released = request('GET', f'/invitations/results/{contest}', token=user)
    assert released['points'] == 7 and released['mcq_results'][0]['explanation'].startswith('7 has exactly')
    print('PASS missing heartbeat, same-attempt recovery, stable shuffle, starter code and limits, negative marks, private answer receipt, real partial scoring, and released explanations')


if __name__ == '__main__':
    main()
