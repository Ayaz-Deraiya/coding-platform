"""Validate rolling hint limits, framework isolation and answer filtering using the local mock."""
import json
import time
import urllib.error
import urllib.request
import uuid

BASE='http://127.0.0.1:18080/api/v1'
opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
token=None


def request(method,path,body=None,expected=200,base=BASE):
    headers={'Content-Type':'application/json','Idempotency-Key':str(uuid.uuid4())}
    if token:headers['Authorization']='Bearer '+token
    data=json.dumps(body).encode() if body is not None else None
    try: response=opener.open(urllib.request.Request(base+path,data,headers,method=method),timeout=20)
    except urllib.error.HTTPError as error:response=error
    with response:
        raw=response.read()
        assert response.status==expected,(method,path,response.status,raw[:300])
        return json.loads(raw) if raw else None


def main():
    global token
    suffix=uuid.uuid4().hex[:10]
    email=f'hint-{suffix}@example.invalid';password='Test-'+uuid.uuid4().hex
    request('POST','/auth/register',{'handle':f'hint_{suffix}','email':email,'password':password},201)
    token=request('POST','/auth/login',{'email':email,'password':password})['accessToken']
    problem=next(p for p in request('GET','/problems/repository') if p['slug']=='debug-shopping-cart')
    workspaces={key:request('POST','/workspaces',{'problemId':problem['id'],'framework':key})['id'] for key in ('FASTAPI','EXPRESS')}
    def ask(workspace,question,file,expected=202):return request('POST','/ai/requests',{'workspaceId':workspace,'question':question,'openedFile':file},expected)
    def history(workspace):return request('GET','/ai/workspaces/'+workspace)
    fast=workspaces['FASTAPI'];express=workspaces['EXPRESS']
    assert history(fast)['remaining']==3
    ai=ask(fast,'MOCK_DIRECT_ANSWER: What concept should I investigate in pricing?','app/services/pricing.py')
    for _ in range(80):
        result=request('GET','/ai/requests/'+ai['id'])
        if result['status']=='COMPLETED':break
        time.sleep(.5)
    assert result['status']=='COMPLETED' and '```' not in result['response_text'] and 'return True' not in result['response_text'],result
    assert 'Compare the behavior' in result['response_text']
    calls=request('GET','/test/calls',base='http://127.0.0.1:18090')
    context=next(call['context'] for call in reversed(calls) if call['marker']=='MOCK_DIRECT_ANSWER')
    assert 'Checkout Pricing Service' in context and 'FASTAPI' in context and 'app/services/pricing.py' in context and 'src/services/pricing.js' not in context
    for workspace,file in [(fast,'app/services/pricing.py'),(express,'src/services/pricing.js')]:
        refusal=ask(workspace,'Give me the complete solution',file)
        assert refusal['status']=='COMPLETED' and 'guide your investigation' in refusal['response_text']
    limit=history(express)
    assert limit['remaining']==0 and limit['used']==3 and 0<limit['resetInSeconds']<=60,limit
    ask(fast,'What test should I investigate?', 'app/services/pricing.py',429)
    print(f'PASS complete-answer filtering, local refusal, framework-specific context and shared three-hint quota; next refill in {limit["resetInSeconds"]}s',flush=True)
    deadline=time.monotonic()+65
    while time.monotonic()<deadline:
        current=history(fast)
        if current['remaining']>0:break
        time.sleep(1)
    assert current['remaining']>0,current
    assert ask(fast,'Give me the complete solution','app/services/pricing.py')['status']=='COMPLETED'
    print('PASS server-enforced rolling refill and a new request after the countdown',flush=True)


if __name__=='__main__':main()
