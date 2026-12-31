"""Synthetic proctoring integration test. Uses a generated solid-color JPEG, never a person's photo."""
import argparse
import base64
import datetime as dt
import hashlib
import hmac
import io
import json
import subprocess
import time
import urllib.error
import urllib.request
import uuid
from PIL import Image


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--admin-email', required=True)
    parser.add_argument('--admin-password', required=True)
    parser.add_argument('--base', default='http://127.0.0.1:18080/api/v1')
    parser.add_argument('--postgres-container', default='bhantar-assessment-test-postgres-1')
    parser.add_argument('--analytics', action='store_true')
    args = parser.parse_args()
    suffix = uuid.uuid4().hex[:10]
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def request(method, path, body=None, token=None, expected=200, raw=None, content_type=None, binary=False):
        headers = {'Authorization': f'Bearer {token}'} if token else {}
        if body is not None:
            raw = json.dumps(body).encode(); headers['Content-Type'] = 'application/json'
        if content_type:
            headers['Content-Type'] = content_type
        try:
            response = opener.open(urllib.request.Request(args.base + path, data=raw, headers=headers, method=method), timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            data = response.read()
            assert response.status == expected, f'{method} {path}: expected {expected}, got {response.status}: {data[:200]}'
            return data if binary else json.loads(data) if data else None

    def register(name):
        email = f'{name}-{suffix}@example.invalid'; password = 'Test-' + uuid.uuid4().hex
        user = request('POST', '/auth/register', {'handle': f'{name}_{suffix}', 'email': email, 'password': password}, expected=201)
        return user['id'], request('POST', '/auth/login', {'email': email, 'password': password})['accessToken']

    admin = request('POST', '/auth/login', {'email': args.admin_email, 'password': args.admin_password})['accessToken']
    maker_id, maker = register('monitor_maker'); other_id, other = register('monitor_other'); user_id, user = register('monitor_user')
    for id in (maker_id, other_id):
        request('PUT', f'/admin/users/{id}/contest-maker', {'enabled': True}, admin)
    question = request('POST', '/question-bank', {'slug': f'monitor-{suffix}', 'statementMd': 'Choose answer', 'questionType': 'MCQ', 'mcqOptions': ['A', 'B'], 'correctOptions': [0], 'visibility': 'PRIVATE'}, maker, 201)
    request('POST', f'/question-bank/{question["id"]}/publish', {}, maker)
    policy = {'camera': True, 'tabSwitch': True, 'fullscreen': True, 'periodicPhotos': True, 'facePresence': True, 'baseline': True, 'photoInterval': 60, 'samplingSeconds': 2, 'graceSeconds': 6, 'incidentCooldownSeconds': 60, 'continuityThreshold': .65, 'warningThreshold': 3, 'reviewRequired': True, 'retentionDays': 30, 'availabilityWeight': 40, 'singleFaceWeight': 35, 'usableWeight': 25}
    start = dt.datetime.now(dt.timezone.utc) + dt.timedelta(seconds=12)
    draft = {'slug': f'monitor-contest-{suffix}', 'title': 'Monitoring test', 'startsAt': start.isoformat(), 'endsAt': (start+dt.timedelta(minutes=15)).isoformat(), 'attemptDurationSeconds': 600, 'maxParticipants': 1, 'questions': [{'problemId': question['id'], 'points': 10}], 'proctoring': policy}
    for seconds in range(30, 301, 30):
        selection = {**draft, 'slug': f'interval-{seconds}-{suffix}', 'proctoring': {**policy, 'photoInterval': seconds}}
        item = request('POST', '/assessment-contests', selection, maker, 201)
        detail = request('GET', f'/assessment-contests/{item["id"]}', token=maker)
        assert json.loads(detail['proctoring_policy'])['photoInterval'] == seconds
    request('POST', '/assessment-contests', {**draft, 'proctoring': {**policy, 'photoInterval': 45}}, maker, 400)
    contest = request('POST', '/assessment-contests', draft, maker, 201)['id']
    request('POST', f'/assessment-contests/{contest}/invitations', {'recipients': [{'userId': user_id}]}, maker)
    request('POST', f'/assessment-contests/{contest}/publish', {}, maker)
    invite = next(item for item in request('GET', '/invitations', token=user) if item['id'] == contest)
    request('POST', f'/invitations/{invite["invitation_id"]}/accept', {}, user)
    while dt.datetime.now(dt.timezone.utc) < start + dt.timedelta(milliseconds=250):
        time.sleep(.2)
    request('POST', f'/attempts/{contest}/start', {'consent': False}, user, 400)
    attempt = request('POST', f'/attempts/{contest}/start', {'consent': True}, user)['attemptId']
    session = request('POST', '/proctoring/sessions', {'contestId': contest}, user)
    session_id = session['sessionId']; key = base64.urlsafe_b64decode(session['key'] + '=' * (-len(session['key']) % 4))
    now = int(time.time()*1000)
    types = ['INITIAL_PHOTO', 'SCHEDULED_PHOTO', 'FACE_MISMATCH', 'TAB_HIDDEN', 'FULLSCREEN_EXIT', 'FACE_ABSENCE', 'MULTIPLE_FACES', 'CAMERA_INTERRUPTION', 'NETWORK_DOWN']
    events = [{'id': str(uuid.uuid4()), 'sequence': index+1, 'type': kind, 'startedAt': now, 'endedAt': now, 'confidence': .75, 'imageQuality': .8} for index, kind in enumerate(types)]
    metrics = {'availableMs': 15000, 'singleFaceMs': 12000, 'usableMs': 14000, 'monitoredMs': 15000, 'unmonitoredMs': 5000, 'faceAbsenceMs': 1000, 'faceAbsenceCount': 1, 'mismatchCount': 1, 'multipleFaceCount': 1}

    def signed(events, metrics, batch_id=None, bad=False):
        payload = json.dumps({'batchId': batch_id or str(uuid.uuid4()), 'events': events, 'metrics': metrics, 'timestamp': int(time.time()*1000)}, separators=(',', ':'))
        digest = hmac.new(key, payload.encode(), hashlib.sha256).digest()
        signature = base64.urlsafe_b64encode(digest).decode().rstrip('=')
        return {'payload': payload, 'signature': 'invalid' if bad else signature}

    endpoint = f'/proctoring/sessions/{session_id}/events'
    request('POST', endpoint, signed(events, metrics, bad=True), user, 401)
    request('POST', endpoint, signed(events, metrics), other, 404)
    batch = signed(events, metrics)
    result = request('POST', endpoint, batch, user)
    assert result['acknowledgedSequence'] == len(events) and result['score'] == 69, result
    assert request('POST', endpoint, batch, user) == result
    request('POST', endpoint, signed(events, {**metrics, 'availableMs': 15001}, json.loads(batch['payload'])['batchId']), user, 409)
    # A new batch with the exact persisted events is idempotent; a later gap is flagged.
    request('POST', endpoint, signed(events, metrics), user)
    extra = {'id': str(uuid.uuid4()), 'sequence': len(events)+2, 'type': 'SCHEDULED_PHOTO', 'startedAt': now, 'endedAt': now}
    request('POST', endpoint, signed([extra], metrics), user)

    image = io.BytesIO(); Image.new('RGB', (64, 48), (90, 120, 150)).save(image, 'JPEG')
    jpeg = image.getvalue()
    def upload(event, token, expected=201):
        boundary = uuid.uuid4().hex
        payload = b''.join([f'--{boundary}\r\nContent-Disposition: form-data; name="eventId"\r\n\r\n{event}\r\n'.encode(), f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="synthetic.jpg"\r\nContent-Type: image/jpeg\r\n\r\n'.encode(), jpeg, f'\r\n--{boundary}--\r\n'.encode()])
        return request('POST', f'/proctoring/sessions/{session_id}/photos', token=token, expected=expected, raw=payload, content_type=f'multipart/form-data; boundary={boundary}')
    photo_ids = [upload(event['id'], user)['id'] for event in events[:3]]
    assert upload(events[0]['id'], user)['id'] == photo_ids[0]
    upload(extra['id'], user, 429)
    upload(events[0]['id'], other, 404)
    request('POST', f'/proctoring/photos/{photo_ids[0]}/view-link', {}, other, 404)
    request('POST', f'/proctoring/photos/{photo_ids[0]}/view-link', {}, admin, 400)
    request('POST', f'/proctoring/photos/{photo_ids[0]}/view-link', {'purpose': 'Authorized synthetic support review'}, admin)
    link = request('POST', f'/proctoring/photos/{photo_ids[0]}/view-link', {}, maker)['path']
    assert request('GET', link, binary=True).startswith(b'\xff\xd8')
    request('GET', link.replace('token=', 'token=invalid'), expected=404)
    if args.analytics:
        answer=request('POST',f'/problems/mcq/monitor-{suffix}/answer',{'contestId':contest,'problemId':question['id'],'selectedOptions':[0]},user)
        assert answer['accepted'] and 'correct' not in answer
        request('GET',f'/analytics/contests/{contest}',token=other,expected=404)
        request('GET',f'/analytics/contests/{contest}',token=admin,expected=400)
        request('GET',f'/analytics/contests/{contest}?purpose=Authorized%20synthetic%20review',token=admin)
        overview=request('GET',f'/analytics/contests/{contest}',token=maker)
        assert overview['invited']==1 and overview['started']==1 and overview['active']==1
        participant=request('GET',f'/analytics/contests/{contest}/participants',token=maker)[0]
        assert participant['total_marks']==10 and participant['mcq_marks']==10 and participant['dsa_marks']==0
        assert participant['camera_confidence_score']==69 and participant['tab_switch_count']==1 and participant['sequence_gaps']==1 and participant['invalid_signatures']==1
        detail=request('GET',f'/analytics/contests/{contest}/participants/{attempt}',token=maker)
        assert len(detail['events'])==len(events)+1 and len(detail['photos'])==3
        request('PUT',f'/analytics/contests/{contest}/events/{events[2]["id"]}/review',{'decision':'BENIGN','note':'Synthetic fixture'},other,404)
        csv=request('GET',f'/analytics/contests/{contest}/export',token=maker,binary=True).decode()
        assert 'camera_confidence_score' in csv and 'total_marks' in csv and '/view?' not in csv
        request('GET','/admin/overview',token=maker,expected=403)
        assert request('GET','/admin/overview',token=admin)['registered_users']>=3
    request('POST', f'/attempts/{contest}/finish', {}, user)
    request('POST', endpoint, signed([], metrics), user, 404)
    upload(events[0]['id'], user, 404)
    if args.analytics:
        subprocess.run(['docker','exec',args.postgres_container,'psql','-U','contest','-d','contest','-v','ON_ERROR_STOP=1','-c',f"UPDATE contests SET status='ENDED' WHERE id='{contest}'"],check=True,capture_output=True)
        request('POST',f'/assessment-contests/{contest}/release-results',{},maker,409)
        for event in events:
            if event['type'] not in ('INITIAL_PHOTO','SCHEDULED_PHOTO'):
                request('PUT',f'/analytics/contests/{contest}/events/{event["id"]}/review',{'decision':'BENIGN','note':'Synthetic review'},maker)
        request('POST',f'/assessment-contests/{contest}/release-results',{},maker)
        assert request('GET',f'/invitations/results/{contest}',token=user)['points']==10
        print('PASS tenant-scoped analytics, real assessment marks, camera summary, audit-support access, CSV export, human review and result release',flush=True)
    # Only synthetic evidence created by this test is marked expired.
    ids = ','.join(f"'{value}'" for value in photo_ids)
    subprocess.run(['docker', 'exec', args.postgres_container, 'psql', '-U', 'contest', '-d', 'contest', '-v', 'ON_ERROR_STOP=1', '-c', f"UPDATE proctoring_photos SET expires_at=now()-interval '1 second' WHERE id IN ({ids})"], check=True, capture_output=True)
    deadline = time.monotonic() + 75
    while time.monotonic() < deadline:
        count = subprocess.check_output(['docker', 'exec', args.postgres_container, 'psql', '-U', 'contest', '-d', 'contest', '-Atc', f'SELECT count(*) FROM proctoring_photos WHERE id IN ({ids})']).decode().strip()
        if count == '0':
            break
        time.sleep(2)
    assert count == '0', 'Automatic evidence retention did not remove expired metadata'
    print('PASS all ten photograph intervals, consent gate, signed telemetry, duplicate replay, sequence gap, camera score, JPEG evidence authorization and cooldown, finish cutoff and automatic retention')


if __name__ == '__main__':
    main()
