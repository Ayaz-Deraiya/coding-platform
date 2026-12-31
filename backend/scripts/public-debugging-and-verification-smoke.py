"""Validate public repository practice and email-code verification using Mailpit only."""
import argparse
import datetime as dt
import json
import re
import time
import urllib.error
import urllib.request
import uuid
from repository_practice_examples import cart
from repository_framework_examples import variants


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--base',default='http://127.0.0.1:18080/api/v1')
    parser.add_argument('--mailpit',default='http://127.0.0.1:18085')
    parser.add_argument('--admin-email',required=True)
    parser.add_argument('--admin-password',required=True)
    args=parser.parse_args()
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    suffix=uuid.uuid4().hex[:10]
    def request(method,path,body=None,token=None,expected=200,base=None,headers=None):
        headers=dict(headers or {})
        if token: headers['Authorization']=f'Bearer {token}'
        if body is not None: headers['Content-Type']='application/json'
        data=json.dumps(body).encode() if body is not None else None
        try:
            response=opener.open(urllib.request.Request((base or args.base)+path,data,headers,method=method),timeout=20)
        except urllib.error.HTTPError as error: response=error
        with response:
            result=response.read()
            assert response.status==expected,(method,path,response.status,result[:200])
            return json.loads(result) if result else None

    admin=request('POST','/auth/login',{'email':args.admin_email,'password':args.admin_password})['accessToken']

    def create_verified_user(name):
        email=f'{name}-{suffix}@example.invalid'; password='Test-'+uuid.uuid4().hex
        registration={'handle':f'{name}_{suffix}','email':email,'password':password}
        pending=request('POST','/auth/register',registration,expected=202)
        assert pending['verificationRequired'] and 'id' not in pending
        assert not any(item['email']==email for item in request('GET','/admin/users?limit=100',token=admin)), 'Unverified signup created a user row'
        request('POST','/auth/login',{'email':email,'password':password},expected=401)
        request('POST','/auth/register',registration,expected=429)
        for _ in range(20):
            inbox=request('GET','/api/v1/messages',base=args.mailpit)
            messages=[item for item in inbox['messages'] if email in json.dumps(item)]
            if messages: break
            time.sleep(.5)
        assert len(messages)==1
        mail=request('GET',f'/api/v1/message/{messages[0]["ID"]}',base=args.mailpit)
        assert 'Online Judge' in mail['Subject'] and 'from us, the Online Judge platform' in mail['Text']
        code=re.search(r'verification code is: (\d{6})',mail['Text']).group(1)
        request('POST','/auth/register/verify',{'email':email,'code':'000001' if code!='000001' else '000002'},expected=400)
        account=request('POST','/auth/register/verify',{'email':email,'code':code},expected=201)
        request('POST','/auth/register/verify',{'email':email,'code':code},expected=400)
        assert any(item['id']==account['id'] for item in request('GET','/admin/users?limit=100',token=admin)), 'Verified signup did not create a user'
        duplicate=request('POST','/auth/register',registration,expected=409)
        assert 'Email is already registered' in duplicate['message']
        duplicate_handle=request('POST','/auth/register',{**registration,'email':f'other-{email}'},expected=409)
        assert 'Handle is already taken' in duplicate_handle['message']
        return account['id'],request('POST','/auth/login',{'email':email,'password':password})['accessToken']

    user_id,user=create_verified_user('debug_practice')
    _,other=create_verified_user('debug_other')
    print('PASS email OTP before account creation, no pending user row, branded verification, duplicate messages, resend cooldown and one-use verification',flush=True)
    problems=request('GET','/problems/repository')
    assert len(problems)>=3
    problem=next(item for item in problems if item['slug']=='debug-shopping-cart')
    assert request('GET','/problems/repository/debug-shopping-cart')['id']==problem['id']
    workspace=request('POST','/workspaces',{'problemId':problem['id'],'contestId':None},user)['id']
    request('GET',f'/workspaces/{workspace}',token=other,expected=404)
    snapshot=request('GET',f'/workspaces/{workspace}',token=user)
    assert snapshot['entrypoint']=='main.py' and 'hiddenBundleId' not in snapshot
    request('PUT',f'/workspaces/{workspace}/files',{'path':'main.py','content':'bad','version':snapshot['version']},user,403)
    def finished(path):
        for _ in range(90):
            result=request('GET',path,token=user)
            if result['state']=='FINISHED': return result
            time.sleep(.5)
        raise AssertionError('Real worker timed out')
    initial=request('POST',f'/workspaces/{workspace}/runs',{},user,202)
    assert any(item['verdict']=='WRONG_ANSWER' for item in [finished(f'/runs/{run_id}') for run_id in initial['runIds']])
    project=variants(cart())['FASTAPI']
    version=snapshot['version']
    for path in project['editablePaths']:
        updated=request('PUT',f'/workspaces/{workspace}/files',{'path':path,'content':project['reference'][path],'version':version},user)
        version=updated['version']
    submission=request('POST',f'/workspaces/{workspace}/submit',{},user,202,headers={'Idempotency-Key':str(uuid.uuid4())})['submissionId']
    result=finished(f'/submissions/{submission}')
    assert result['verdict']=='ACCEPTED' and result['total_tests']==len(cart()['hidden']),result
    print('PASS public debugging examples, isolated practice editing, restricted files, real public and hidden judge execution',flush=True)
    history=request('GET',f'/ai/workspaces/{workspace}',token=user)
    assert history['enabled'] and history['allowance']==3
    request('GET',f'/ai/workspaces/{workspace}',token=other,expected=404)
    ai=request('POST','/ai/requests',{'workspaceId':workspace,'question':'Explain how to test the subtotal calculation.','openedFile':'app/services/pricing.py'},user,202,headers={'Idempotency-Key':str(uuid.uuid4())})
    for _ in range(80):
        status=request('GET',f'/ai/requests/{ai["id"]}',token=user)
        if status['status'] in ('COMPLETED','FAILED','CANCELLED'): break
        time.sleep(1)
    assert status['status']=='COMPLETED' and status['response_text'],status
    print('PASS public practice AI through the isolated mock provider, per-question allowance and ownership checks',flush=True)

    start=dt.datetime.now(dt.timezone.utc)+dt.timedelta(seconds=5)
    contest=request('POST','/assessment-contests',{'slug':f'monitor-required-{suffix}','title':'Mandatory monitoring','startsAt':start.isoformat(),'endsAt':(start+dt.timedelta(minutes=10)).isoformat(),'attemptDurationSeconds':300,'maxParticipants':1,'questions':[{'problemId':problem['id'],'points':100}]},admin,201)['id']
    request('POST',f'/assessment-contests/{contest}/invitations',{'recipients':[{'userId':user_id}]},admin)
    request('POST',f'/assessment-contests/{contest}/publish',{},admin)
    invitation=next(item for item in request('GET','/invitations',token=user) if item['id']==contest)
    policy=json.loads(invitation['proctoring_policy'])
    assert all(policy[key] for key in ('camera','fullscreen','tabSwitch','facePresence','baseline','periodicPhotos'))
    request('POST',f'/invitations/{invitation["invitation_id"]}/accept',{},user)
    while dt.datetime.now(dt.timezone.utc)< start+dt.timedelta(milliseconds=200): time.sleep(.2)
    request('POST',f'/attempts/{contest}/start',{},user,400)
    request('POST',f'/attempts/{contest}/start',{'consent':True},user)
    assert request('POST','/proctoring/sessions',{'contestId':contest},user)['key']
    request('POST',f'/attempts/{contest}/finish',{},user)
    print('PASS mandatory assessment policy, consent gate and monitoring session startup',flush=True)

if __name__=='__main__': main()
