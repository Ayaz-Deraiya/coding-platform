"""Exercise optional delivery against a local Mailpit SMTP catcher only."""
import argparse
import datetime as dt
import json
import time
import urllib.error
import urllib.request
import uuid


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--base', default='http://127.0.0.1:18084/api/v1')
    parser.add_argument('--mailpit', default='http://127.0.0.1:18085')
    parser.add_argument('--admin-email', required=True)
    parser.add_argument('--admin-password', required=True)
    args = parser.parse_args()
    suffix = uuid.uuid4().hex[:10]
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def request(method, path, body=None, token=None, expected=200, base=None):
        headers = {'Authorization': f'Bearer {token}'} if token else {}
        if body is not None:
            headers['Content-Type'] = 'application/json'
        data = json.dumps(body).encode() if body is not None else None
        try:
            response = opener.open(urllib.request.Request((base or args.base)+path, data, headers, method=method), timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            payload = response.read()
            assert response.status == expected, (method, path, response.status, payload[:300])
            return json.loads(payload) if payload else None

    def register(email, handle):
        password = 'Test-' + uuid.uuid4().hex
        account = request('POST', '/auth/register', {'handle': handle, 'email': email, 'password': password}, expected=201)
        return account['id'], request('POST', '/auth/login', {'email': email, 'password': password})['accessToken']

    admin = request('POST', '/auth/login', {'email': args.admin_email, 'password': args.admin_password})['accessToken']
    owner, maker = register(f'mail-maker-{suffix}@example.invalid', f'mailmaker_{suffix}')
    request('PUT', f'/admin/users/{owner}/contest-maker', {'enabled': True}, admin)
    question = request('POST', '/question-bank', {'slug': f'mail-question-{suffix}', 'statementMd': 'Choose A.', 'questionType': 'MCQ', 'visibility': 'PRIVATE', 'mcqOptions': ['A', 'B'], 'correctOptions': [0]}, maker, 201)
    request('POST', f'/question-bank/{question["id"]}/publish', {}, maker)
    start = dt.datetime.now(dt.timezone.utc) + dt.timedelta(minutes=2)
    contest = request('POST', '/assessment-contests', {'slug': f'mail-{suffix}', 'title': 'Mail delivery fixture', 'startsAt': start.isoformat(), 'endsAt': (start+dt.timedelta(minutes=10)).isoformat(), 'attemptDurationSeconds': 300, 'maxParticipants': 2, 'questions': [{'problemId': question['id'], 'points': 10}]}, maker, 201)['id']
    recipient = f'mail-recipient-{suffix}@example.invalid'
    imported = request('POST', f'/assessment-contests/{contest}/invitations', {'recipients': [{'email': recipient}]}, maker)
    token = imported['rows'][0]['invitationToken']
    assert request('GET', f'/assessment-contests/{contest}/invitations', token=maker)[0]['delivery_status'] == 'QUEUED'
    time.sleep(2)
    inbox = request('GET', '/api/v1/messages', base=args.mailpit)
    assert not any(recipient in json.dumps(item) for item in inbox['messages']), 'Draft invitation sent prematurely'
    request('POST', f'/assessment-contests/{contest}/publish', {}, maker)
    for _ in range(30):
        inbox = request('GET', '/api/v1/messages', base=args.mailpit)
        messages = [item for item in inbox['messages'] if recipient in json.dumps(item)]
        if messages:
            break
        time.sleep(1)
    assert len(messages) == 1, 'Expected one mail in the local catcher'
    message = request('GET', f'/api/v1/message/{messages[0]["ID"]}', base=args.mailpit)
    assert f'https://assessment.example.invalid/invite#{token}' in message['Text']
    assert request('GET', f'/assessment-contests/{contest}/invitations', token=maker)[0]['delivery_status'] == 'SENT'
    _, invitee = register(recipient, f'mailrecipient_{suffix}')
    accepted = request('POST', '/invitations/redeem', {'token': token}, invitee)
    assert accepted['contestId'] == contest and accepted['status'] == 'ACCEPTED'
    print('PASS queued draft, SMTP delivery after publication, intended recipient, secure registration link and redemption')


if __name__ == '__main__':
    main()
