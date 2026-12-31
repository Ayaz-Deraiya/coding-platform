"""Integration test for two API instances using the isolated local mock provider."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import datetime as dt
import io
import json
import time
import urllib.error
import urllib.request
import uuid
import zipfile


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--admin-email', required=True)
    parser.add_argument('--admin-password', required=True)
    parser.add_argument('--api', default='http://127.0.0.1:18080/api/v1')
    parser.add_argument('--second-api', default='http://127.0.0.1:18081/api/v1')
    parser.add_argument('--mock', default='http://127.0.0.1:18090/test/calls')
    args = parser.parse_args()
    suffix = uuid.uuid4().hex[:10]
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def request(method, path, body=None, token=None, expected=200, base=None, headers=None, raw=None):
        headers = dict(headers or {})
        if token:
            headers['Authorization'] = f'Bearer {token}'
        if body is not None:
            raw = json.dumps(body).encode(); headers['Content-Type'] = 'application/json'
        try:
            response = opener.open(urllib.request.Request((base or args.api) + path, data=raw, headers=headers, method=method), timeout=30)
        except urllib.error.HTTPError as ex:
            response = ex
        with response:
            payload = response.read()
            assert response.status == expected, f'{method} {path}: expected {expected}, got {response.status}: {payload[:200]}'
            return json.loads(payload) if payload else None

    def register(name):
        email = f'{name}-{suffix}@example.invalid'; password = 'Test-' + uuid.uuid4().hex
        created = request('POST', '/auth/register', {'handle': f'{name}_{suffix}', 'email': email, 'password': password}, expected=201)
        session = request('POST', '/auth/login', {'email': email, 'password': password})
        return {'id': created['id'], 'token': session['accessToken']}

    admin = request('POST', '/auth/login', {'email': args.admin_email, 'password': args.admin_password})['accessToken']
    settings = request('GET', '/admin/ai', token=admin)
    assert settings['base_url'].startswith('http://ai-mock:') and settings['configured'], 'Refusing to test against a real provider'
    request('PUT', '/admin/ai', {'provider': 'nvidia', 'model': 'nvidia/nemotron-3.5-lightning-30b-a3b', 'temperature': .3, 'maxOutputTokens': 1024, 'reasoningBudget': 256, 'timeoutSeconds': 5, 'requestsPerMinute': 5, 'contextTokens': 5000, 'contestantAllowance': 20}, admin)
    maker = register('ai_maker')
    request('PUT', f'/admin/users/{maker["id"]}/contest-maker', {'enabled': True}, admin)
    with ThreadPoolExecutor(max_workers=8) as executor:
        people = list(executor.map(lambda index: register(f'ai_{index}'), range(20)))
    bundle = request('POST', '/question-bank/test-bundles', {'tests': [{'input': '1', 'expected': '1'}]}, maker['token'], 201)
    archive = io.BytesIO()
    with zipfile.ZipFile(archive, 'w') as zf:
        zf.writestr('main.py', 'password = "PRIVATE_CREDENTIAL_SENTINEL"\nprint(input())\n')
        zf.writestr('restricted.py', '# RESTRICTED_FILE_SENTINEL')
    metadata = {'slug': f'ai-repo-{suffix}', 'repositoryName': 'AI sandbox', 'statementMd': 'Fix the echo script.', 'difficulty': 'EASY', 'visibility': 'PRIVATE', 'entrypoint': 'main.py', 'editablePaths': ['main.py'], 'restrictedPaths': ['restricted.py'], 'publicTests': [{'input': '1', 'expected': '1'}], 'hiddenBundleId': bundle['id'], 'executionSeconds': 2, 'aiEnabled': True, 'aiRequestAllowance': 4}
    boundary = uuid.uuid4().hex
    parts = [f'--{boundary}\r\nContent-Disposition: form-data; name="metadata"\r\nContent-Type: application/json\r\n\r\n'.encode(), json.dumps(metadata).encode(), f'\r\n--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="repo.zip"\r\nContent-Type: application/zip\r\n\r\n'.encode(), archive.getvalue(), f'\r\n--{boundary}--\r\n'.encode()]
    question = request('POST', '/repositories', token=maker['token'], expected=201, raw=b''.join(parts), headers={'Content-Type': f'multipart/form-data; boundary={boundary}'})
    start = dt.datetime.now(dt.timezone.utc) + dt.timedelta(seconds=8)
    contest = request('POST', '/assessment-contests', {'slug': f'ai-contest-{suffix}', 'title': 'AI integration test', 'startsAt': start.isoformat(), 'endsAt': (start+dt.timedelta(minutes=20)).isoformat(), 'attemptDurationSeconds': 900, 'maxParticipants': 20, 'questions': [{'problemId': question['id'], 'points': 10}]}, maker['token'], 201)
    contest_id = contest['id']
    request('POST', f'/assessment-contests/{contest_id}/invitations', {'recipients': [{'userId': p['id']} for p in people]}, maker['token'])
    request('POST', f'/assessment-contests/{contest_id}/publish', {}, maker['token'])
    for person in people:
        invitation = next(item for item in request('GET', '/invitations', token=person['token']) if item['id'] == contest_id)
        request('POST', f'/invitations/{invitation["invitation_id"]}/accept', {}, person['token'])
    while dt.datetime.now(dt.timezone.utc) < start + dt.timedelta(milliseconds=200):
        time.sleep(.2)
    for person in people:
        assert request('POST', f'/attempts/{contest_id}/start', {'consent': True}, person['token'])['status'] == 'ACTIVE'
        person['workspace'] = request('POST', '/workspaces', {'contestId': contest_id, 'problemId': question['id']}, person['token'])['id']
    before = len(json.loads(opener.open(args.mock).read()))

    def enqueue(index):
        person = people[index]; person['key'] = str(uuid.uuid4())
        marker = ' MOCK_RATE_LIMIT' if index == 0 else ' MOCK_TIMEOUT' if index == 1 else ''
        person['ask'] = {'workspaceId': person['workspace'], 'question': f'Help with echo {index}{marker}', 'openedFile': 'main.py'}
        person['base'] = args.api if index % 2 == 0 else args.second_api
        person['request'] = request('POST', '/ai/requests', person['ask'], person['token'], 202, person['base'], {'Idempotency-Key': person['key']})
        return person

    with ThreadPoolExecutor(max_workers=20) as executor:
        queued = list(executor.map(enqueue, range(20)))
    assert len({p['request']['id'] for p in queued}) == 20, 'Lost or duplicate queue requests'
    queued.sort(key=lambda p: p['request'].get('queue_position', 0))
    last = next(p for p in reversed(queued) if p['request']['status'] == 'QUEUED')
    duplicate = request('POST', '/ai/requests', last['ask'], last['token'], 202, args.second_api if last['base'] == args.api else args.api, {'Idempotency-Key': last['key']})
    assert duplicate['id'] == last['request']['id'], 'Idempotency was not global'
    request('POST', '/ai/requests', last['ask'], last['token'], 409, last['base'], {'Idempotency-Key': str(uuid.uuid4())})
    request('GET', f'/ai/requests/{last["request"]["id"]}', token=people[0]['token'] if people[0]['id'] != last['id'] else people[1]['token'], expected=404)
    keep = {p['request']['id'] for p in queued[:7]} | {people[0]['request']['id'], people[1]['request']['id']}
    keep.discard(last['request']['id'])
    for person in queued:
        if person['request']['id'] not in keep:
            request('DELETE', f'/ai/requests/{person["request"]["id"]}', token=person['token'])
    print('PASS 20 simultaneous requests, globally idempotent queue, one outstanding request per contestant, authorization and cancellation', flush=True)

    deadline = time.monotonic() + 240
    active = [person for person in people if person['request']['id'] in keep]
    results = {}
    while active and time.monotonic() < deadline:
        for person in active[:]:
            state = request('GET', f'/ai/requests/{person["request"]["id"]}', token=person['token'], base=person['base'])
            if state['status'] in ('COMPLETED', 'FAILED', 'CANCELLED'):
                results[state['id']] = state; active.remove(person)
        time.sleep(2)
    assert not active, 'Queue failed to complete within its measured rate window'
    assert all(result['status'] == 'COMPLETED' for result in results.values()), results
    for person in people[:2]:
        assert results[person['request']['id']]['dispatch_attempts'] >= 2, '429 or timeout retry was not exercised'
    calls = json.loads(opener.open(args.mock).read())[before:]
    assert len(calls) >= 6, 'Not enough mock calls to evaluate rolling limit'
    timestamps = sorted(call['timestamp'] for call in calls)
    assert all(timestamps[i+5]-timestamps[i] >= 60 for i in range(len(timestamps)-5)), 'The global rolling five-RPM limit was violated'
    for call in calls:
        assert 'PRIVATE_CREDENTIAL_SENTINEL' not in call['context'] and 'RESTRICTED_FILE_SENTINEL' not in call['context'], 'Sensitive context leaked'
        assert call['model'] == 'nvidia/nemotron-3.5-lightning-30b-a3b'
    usage = request('GET', '/admin/ai', token=admin)['usage']
    assert usage['failures'] >= 2 and usage['prompt_tokens'] >= 120 * len(results)
    for person in people:
        request('POST', f'/attempts/{contest_id}/finish', {}, person['token'])
    print(f'PASS {len(calls)} mock upstream calls, rolling five-RPM limit across two instances, 429 and timeout retries, token usage and sensitive-context exclusion', flush=True)


if __name__ == '__main__':
    main()
