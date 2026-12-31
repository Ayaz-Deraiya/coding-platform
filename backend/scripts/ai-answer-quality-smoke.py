"""Exercise general routing and quality retries with the isolated mock provider."""
import json
import sys
import time
import urllib.request
import uuid

BASE='http://127.0.0.1:18080/api/v1'
opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
token=None


def request(method,path,body=None,base=BASE):
    headers={'Content-Type':'application/json','Idempotency-Key':str(uuid.uuid4())}
    if token: headers['Authorization']='Bearer '+token
    data=json.dumps(body).encode() if body is not None else None
    with opener.open(urllib.request.Request(base+path,data,headers,method=method),timeout=20) as response:
        return json.load(response)


def register_workspace():
    global token
    suffix=uuid.uuid4().hex[:10]
    email=f'quality-{suffix}@example.invalid';password='Test-'+uuid.uuid4().hex
    request('POST','/auth/register',{'handle':f'quality_{suffix}','email':email,'password':password})
    token=request('POST','/auth/login',{'email':email,'password':password})['accessToken']
    problem=next(item for item in request('GET','/problems/repository') if item['slug']=='debug-shopping-cart')
    return request('POST','/workspaces',{'problemId':problem['id'],'framework':'SPRING_BOOT'})['id']


def references_smoke():
    workspace=register_workspace()
    result=request('POST','/ai/requests',{'workspaceId':workspace,'question':'list down all the classes in which object of service class is used'})
    assert result['status']=='COMPLETED' and result['dispatch_attempts']==0,result
    assert 'EvaluationController' in result['response_text'] and 'qualified access' in result['response_text'],result
    assert 'src/main/java/' in result['response_text'] and 'UserController' not in result['response_text'],result
    history=request('GET','/ai/workspaces/'+workspace)['requests']
    assert history[0]['response_text']==result['response_text'],history
    print('PASS source-wide service reference lookup, real workspace evidence, zero provider calls',flush=True)


def main():
    workspace=register_workspace()
    def ask(question):return request('POST','/ai/requests',{'workspaceId':workspace,'question':question,'openedFile':'src/main/java/Service.java'})
    result=ask('how to get current data time in spring boot ?')
    assert result['status']=='COMPLETED' and result['dispatch_attempts']==0
    assert 'LocalDateTime.now()' in result['response_text'] and 'Instant.now()' in result['response_text']
    print('PASS screenshot question: direct Java time answer, zero provider calls',flush=True)
    result=ask('How to create a list in Java? MOCK_INCOMPLETE_ANSWER')
    deadline=time.monotonic()+140
    while time.monotonic()<deadline:
        result=request('GET','/ai/requests/'+result['id'])
        if result['status'] in ('COMPLETED','FAILED','CANCELLED'):break
        assert not result['response_text'],result
        time.sleep(1)
    assert result['status']=='COMPLETED' and result['dispatch_attempts']==2,result
    assert 'ArrayList' in result['response_text'] and 'examining' not in result['response_text'],result
    calls=request('GET','/test/calls',base='http://127.0.0.1:18090')
    relevant=[call for call in calls if call['marker']=='MOCK_INCOMPLETE_ANSWER']
    assert len(relevant)==2,relevant
    assert all(call['context'].startswith('MODE: GENERAL_PROGRAMMING') and 'RETRIEVED CODE' not in call['context'] and 'PROBLEM REQUIREMENTS' not in call['context'] for call in relevant)
    print('PASS bad model answer withheld, retried, corrected answer delivered without repository context',flush=True)
    result=ask('i want to convert string to integer in spring boot how to do that ? MOCK_GENERAL_QUESTION')
    deadline=time.monotonic()+140
    while time.monotonic()<deadline:
        result=request('GET','/ai/requests/'+result['id'])
        if result['status'] in ('COMPLETED','FAILED','CANCELLED'):break
        time.sleep(1)
    assert result['status']=='COMPLETED' and 'Integer.parseInt' in result['response_text'],result
    assert 'NumberFormatException' in result['response_text'],result
    calls=request('GET','/test/calls',base='http://127.0.0.1:18090')
    relevant=[call for call in calls if call['marker']=='MOCK_GENERAL_QUESTION']
    assert relevant and all(call['context'].startswith('MODE: GENERAL_PROGRAMMING') and 'RETRIEVED CODE' not in call['context'] for call in relevant)
    print('PASS informal Java question routes to general provider and preserves code example',flush=True)


if __name__=='__main__':
    if '--references-only' in sys.argv:references_smoke()
    else:main()
