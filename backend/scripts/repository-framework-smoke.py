"""Exercise the three real framework runtimes using a disposable test account."""
import argparse
import json
import time
import urllib.request
import uuid
from repository_practice_examples import exercises
from repository_framework_examples import variants


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--base', default='http://127.0.0.1:18080/api/v1')
    parser.add_argument('--email', required=True)
    parser.add_argument('--password', required=True)
    parser.add_argument('--framework', choices=['FASTAPI','SPRING_BOOT','EXPRESS'])
    args=parser.parse_args()
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    token=None

    def request(method,path,body=None):
        headers={'Content-Type':'application/json','Idempotency-Key':str(uuid.uuid4())}
        if token: headers['Authorization']='Bearer '+token
        with opener.open(urllib.request.Request(args.base+path,json.dumps(body).encode() if body is not None else None,headers,method=method),timeout=25) as response:
            return json.load(response)

    def finished(path):
        for _ in range(240):
            result=request('GET',path)
            if result['state']=='FINISHED': return result
            time.sleep(.7)
        raise RuntimeError('Judge timeout '+path)

    token=request('POST','/auth/login',{'email':args.email,'password':args.password})['accessToken']
    problems={p['slug']:p for p in request('GET','/problems/repository')}
    for exercise in exercises():
        problem=problems[exercise['slug']]
        assert problem['framework_count']==3
        assert request('GET','/workspaces/frameworks?problemId='+problem['id'])==['FASTAPI','SPRING_BOOT','EXPRESS']
        workspaces=set()
        for framework,project in variants(exercise).items():
            if args.framework and args.framework!=framework: continue
            workspace=request('POST','/workspaces',{'problemId':problem['id'],'framework':framework})['id']
            assert workspace not in workspaces
            workspaces.add(workspace)
            snapshot=request('GET','/workspaces/'+workspace)
            assert snapshot['framework']==framework
            version=snapshot['version']
            # Restore the seeded state if a previous smoke run opened this revision.
            for path in project['editablePaths']:
                version=request('PUT',f'/workspaces/{workspace}/files',{'path':path,'content':project['files'][path],'version':version})['version']
            runs=request('POST',f'/workspaces/{workspace}/runs',{})['runIds']
            results=[finished('/runs/'+run) for run in runs]
            print(exercise['name'],framework,'initial:',[result['verdict'] for result in results],flush=True)
            if not any(result['verdict']=='WRONG_ANSWER' for result in results):
                print([(result['verdict'],result.get('error_output','')[-1600:]) for result in results],flush=True)
                raise AssertionError('Seeded bugs should cause a wrong answer')
            for path in project['editablePaths']:
                version=request('PUT',f'/workspaces/{workspace}/files',{'path':path,'content':project['reference'][path],'version':version})['version']
            submission=request('POST',f'/workspaces/{workspace}/submit',{})['submissionId']
            result=finished('/submissions/'+submission)
            if result['verdict']!='ACCEPTED':
                for run in request('POST',f'/workspaces/{workspace}/runs',{})['runIds']:
                    diagnostic=finished('/runs/'+run)
                    print('Fixed public:',diagnostic['verdict'],diagnostic.get('actual_output','')[:300],diagnostic.get('error_output','')[-1800:],flush=True)
                raise AssertionError(result)
            assert result['total_tests']==10 and result['passed_tests']==10
            print(exercise['name'],framework,'fixed: 10/10',flush=True)


if __name__=='__main__': main()
