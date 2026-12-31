"""Run repository assessment integration checks against an isolated API and real judge worker."""

import argparse
import datetime as dt
import io
import json
import stat
import time
import urllib.error
import urllib.request
import uuid
import zipfile


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--base', default='http://127.0.0.1:18080/api/v1')
    parser.add_argument('--admin-email', required=True)
    parser.add_argument('--admin-password', required=True)
    args = parser.parse_args()
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    suffix = uuid.uuid4().hex[:10]

    def request(method, path, body=None, token=None, expected=200, raw=None, headers=None):
        headers = dict(headers or {})
        if token:
            headers['Authorization'] = f'Bearer {token}'
        data = raw
        if body is not None:
            data = json.dumps(body).encode()
            headers['Content-Type'] = 'application/json'
        try:
            response = opener.open(urllib.request.Request(args.base + path, data=data, headers=headers, method=method), timeout=30)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            payload = response.read()
            assert response.status == expected, f'{method} {path} returned {response.status}, expected {expected}: {payload[:300]}'
            return json.loads(payload) if payload else None

    def user(name):
        email = f'{name}-{suffix}@example.invalid'
        password = 'Test-' + uuid.uuid4().hex
        created = request('POST', '/auth/register', {'handle': f'{name}_{suffix}', 'email': email, 'password': password}, expected=201)
        session = request('POST', '/auth/login', {'email': email, 'password': password})
        return created['id'], session['accessToken']

    def archive(entries):
        output = io.BytesIO()
        with zipfile.ZipFile(output, 'w', zipfile.ZIP_DEFLATED) as zf:
            for path, value in entries:
                zf.writestr(path, value)
        return output.getvalue()

    def repository(metadata, zipped, token, expected):
        boundary = uuid.uuid4().hex
        chunks = [f'--{boundary}\r\nContent-Disposition: form-data; name="metadata"\r\nContent-Type: application/json\r\n\r\n'.encode(), json.dumps(metadata).encode(),
                  f'\r\n--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="repository.zip"\r\nContent-Type: application/zip\r\n\r\n'.encode(), zipped, f'\r\n--{boundary}--\r\n'.encode()]
        return request('POST', '/repositories', token=token, expected=expected, raw=b''.join(chunks), headers={'Content-Type': f'multipart/form-data; boundary={boundary}'})

    admin = request('POST', '/auth/login', {'email': args.admin_email, 'password': args.admin_password})['accessToken']
    owner, maker = user('repo_maker')
    _, other_maker = user('repo_other')
    a, a_token = user('repo_a')
    b, b_token = user('repo_b')
    _, outsider = user('repo_outsider')
    request('PUT', f'/admin/users/{owner}/contest-maker', {'enabled': True}, admin)
    bundle = request('POST', '/question-bank/test-bundles', {'tests': [{'input': '3\n', 'expected': '9\n'}, {'input': '5\n', 'expected': '25\n'}]}, maker, 201)
    metadata = {'slug': f'repository-{suffix}', 'repositoryName': 'Square calculator', 'statementMd': 'Correct the program to print the square of an integer.', 'difficulty': 'EASY', 'visibility': 'PRIVATE', 'entrypoint': 'main.py',
                'editablePaths': ['main.py', 'src/'], 'restrictedPaths': ['helper.py'], 'publicTests': [{'input': '2\n', 'expected': '4\n'}], 'hiddenBundleId': bundle['id'], 'executionSeconds': 3, 'aiEnabled': False, 'aiRequestAllowance': 0}
    repository(metadata, archive([('../escape.py', 'print(1)'), ('main.py', 'print(1)')]), maker, 400)
    symlink = zipfile.ZipInfo('link.py')
    symlink.create_system = 3
    symlink.external_attr = (stat.S_IFLNK | 0o777) << 16
    repository(metadata, archive([('main.py', 'print(1)'), (symlink, '/etc/passwd')]), maker, 400)
    repository(metadata, archive([('main.py', 'x' * (129 * 1024))]), maker, 400)
    valid_zip = archive([('main.py', 'from helper import square\nprint(square(int(input()))+1)\n'), ('helper.py', 'def square(x):\n    return x*x\n')])
    repository(metadata, valid_zip, outsider, 403)
    public_attempt = {**metadata, 'visibility': 'PUBLIC'}
    repository(public_attempt, valid_zip, maker, 400)
    question = repository(metadata, valid_zip, maker, 201)
    request('GET', f'/repositories/{question["id"]}', token=other_maker, expected=403)
    assert not any(item['id'] == question['id'] for item in request('GET', '/problems')), 'Private repository leaked to catalog'

    start = dt.datetime.now(dt.timezone.utc) + dt.timedelta(seconds=8)
    contest = request('POST', '/assessment-contests', {'slug': f'repo-contest-{suffix}', 'title': 'Repository assessment', 'startsAt': start.isoformat(), 'endsAt': (start+dt.timedelta(minutes=15)).isoformat(), 'attemptDurationSeconds': 600, 'maxParticipants': 2, 'questions': [{'problemId': question['id'], 'points': 100}]}, maker, 201)
    contest_id = contest['id']
    request('POST', f'/assessment-contests/{contest_id}/invitations', {'recipients': [{'userId': a}, {'userId': b}]}, maker)
    request('POST', f'/assessment-contests/{contest_id}/publish', {}, maker)
    for token in (a_token, b_token):
        invite = next(item for item in request('GET', '/invitations', token=token) if item['id'] == contest_id)
        request('POST', f'/invitations/{invite["invitation_id"]}/accept', {}, token)
    while dt.datetime.now(dt.timezone.utc) < start + dt.timedelta(milliseconds=200):
        time.sleep(.2)
    for token in (a_token, b_token):
        assert request('POST', f'/attempts/{contest_id}/start', {'consent': True}, token)['status'] == 'ACTIVE'
    opened = {'contestId': contest_id, 'problemId': question['id']}
    wa = request('POST', '/workspaces', opened, a_token)['id']
    wb = request('POST', '/workspaces', opened, b_token)['id']
    assert wa != wb
    request('GET', f'/workspaces/{wa}', token=b_token, expected=404)
    request('POST', '/workspaces', opened, outsider, expected=403)
    before = request('GET', f'/workspaces/{wa}', token=a_token)
    assert 'hiddenBundleId' not in before and len(before['publicTests']) == 1
    request('PUT', f'/workspaces/{wa}/files', {'path': 'helper.py', 'content': 'bad', 'version': before['version']}, a_token, 403)
    request('PUT', f'/workspaces/{wa}/files', {'path': '../escape.py', 'content': 'bad', 'version': before['version']}, a_token, 400)
    updated = request('PUT', f'/workspaces/{wa}/files', {'path': 'main.py', 'content': 'from helper import square\nprint(square(int(input())))\n', 'version': before['version']}, a_token)
    request('PUT', f'/workspaces/{wa}/files', {'path': 'main.py', 'content': 'stale', 'version': before['version']}, a_token, 409)
    assert request('GET', f'/workspaces/{wb}', token=b_token)['files']['main.py'] == before['files']['main.py']
    assert request('GET', f'/workspaces/{wa}', token=a_token)['version'] == updated['version']

    def wait_for(path, token):
        deadline = time.monotonic() + 120
        while time.monotonic() < deadline:
            result = request('GET', path, token=token)
            if result['state'] == 'FINISHED':
                return result
            time.sleep(1)
        raise AssertionError(f'Worker did not finish {path}')

    for workspace, token, verdict in ((wa, a_token, 'ACCEPTED'), (wb, b_token, 'WRONG_ANSWER')):
        run = request('POST', f'/workspaces/{workspace}/runs', {}, token, 202)['runIds'][0]
        assert wait_for(f'/runs/{run}', token)['verdict'] == verdict
        submission = request('POST', f'/workspaces/{workspace}/submit', {}, token, 202, headers={'Idempotency-Key': str(uuid.uuid4())})['submissionId']
        result = wait_for(f'/submissions/{submission}', token)
        assert result['verdict'] == verdict and result['total_tests'] == 2
        assert 'actual_output' not in result and 'expected_text' not in result
    request('POST', f'/attempts/{contest_id}/finish', {}, a_token)
    request('POST', f'/attempts/{contest_id}/finish', {}, b_token)
    request('GET', f'/workspaces/{wa}', token=a_token, expected=403)
    print('PASS real repository archive validation (traversal, symlink, oversized file), tenant privacy, independent workspaces, restricted files, stale version protection, real public and hidden sandbox execution, and final attempt release')


if __name__ == '__main__':
    main()
