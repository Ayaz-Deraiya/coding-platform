"""Publish original multi-framework repository practice exercises through the authoring API."""
import argparse
import io
import json
import urllib.request
import uuid
import zipfile


from repository_practice_examples import exercises
from repository_framework_examples import variants, challenge_statement


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--base',default='http://127.0.0.1:8080/api/v1')
    parser.add_argument('--email',required=True)
    parser.add_argument('--password',required=True)
    parser.add_argument('--force',action='store_true',help='Publish updated framework implementations as new revisions')
    args=parser.parse_args()
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    def request(method,path,body=None,token=None,raw=None,content_type='application/json'):
        headers={'Content-Type':content_type}
        if token: headers['Authorization']=f'Bearer {token}'
        data=raw if raw is not None else json.dumps(body).encode() if body is not None else None
        with opener.open(urllib.request.Request(args.base+path,data,headers,method=method),timeout=30) as response:
            return json.load(response)
    admin=request('POST','/auth/login',{'email':args.email,'password':args.password})['accessToken']
    existing={item['slug']:item for item in request('GET','/problems/repository')}
    for exercise in exercises():
        current=existing.get(exercise['slug'],{})
        problem_id=current.get('id')
        if problem_id and not args.force:
            detail=request('GET',f'/repositories/{problem_id}',token=admin)
            if current.get('framework_count')==3 and detail['seeded_bug_count']==exercise['bug_count'] and detail['repository_name']==exercise['name'] and detail['ai_enabled'] and detail['statement_md']==challenge_statement(exercise):
                continue
        bundle_id=request('POST','/admin/test-bundles',{'tests':[{'input':i,'expected':o} for i,o in exercise['hidden']]},admin)['id']
        framework_variants=variants(exercise)
        statement=challenge_statement(exercise)
        metadata={'slug':exercise['slug'],'repositoryName':exercise['name'],'statementMd':statement,'difficulty':exercise['difficulty'],'visibility':'PUBLIC','entrypoint':'main.py','editablePaths':exercise['editable'],'restrictedPaths':['main.py','README.md'],'publicTests':[{'input':i,'expected':o} for i,o in exercise['public']],'hiddenBundleId':bundle_id,'executionSeconds':6,'aiEnabled':True,'aiRequestAllowance':3,'seededBugCount':exercise['bug_count'],'estimatedMinutes':exercise['minutes'],'variants':{name:{key:project[key] for key in ('entrypoint','editablePaths','restrictedPaths')} for name,project in framework_variants.items()}}
        output=io.BytesIO()
        with zipfile.ZipFile(output,'w',zipfile.ZIP_DEFLATED) as archive:
            for path,content in exercise['files'].items(): archive.writestr(path,content)
            for name, project in framework_variants.items():
                for path,content in project['files'].items(): archive.writestr(f'{name}/{path}',content)
        boundary=uuid.uuid4().hex
        body=(f'--{boundary}\r\nContent-Disposition: form-data; name="metadata"\r\nContent-Type: application/json\r\n\r\n'.encode()+json.dumps(metadata).encode()+f'\r\n--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="exercise.zip"\r\nContent-Type: application/zip\r\n\r\n'.encode()+output.getvalue()+f'\r\n--{boundary}--\r\n'.encode())
        request('PUT' if problem_id else 'POST',f'/repositories/{problem_id}' if problem_id else '/repositories',token=admin,raw=body,content_type=f'multipart/form-data; boundary={boundary}')
        print(f'Published {exercise["name"]}')
    print(f'Public repository practice exercises: {len(request("GET","/problems/repository"))}')


if __name__=='__main__': main()
