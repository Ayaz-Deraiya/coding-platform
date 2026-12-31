"""Publish the validated production-style debugging catalog using the admin API."""
import argparse
import getpass
import io
import json
import urllib.request
import uuid
import zipfile

from production_repository_examples import exercises


PREVIOUS_SLUGS={'debug-shopping-cart','debug-inventory-tracker','debug-temperature-alerts'}


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--base',default='http://127.0.0.1:8080/api/v1')
    parser.add_argument('--email',required=True)
    parser.add_argument('--replace-existing',action='store_true')
    args=parser.parse_args()
    password=getpass.getpass('Administrator password: ')
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    token=None

    def request(method,path,body=None,raw=None,content_type='application/json'):
        headers={'Content-Type':content_type}
        if token:headers['Authorization']='Bearer '+token
        data=raw if raw is not None else json.dumps(body).encode() if body is not None else None
        with opener.open(urllib.request.Request(args.base+path,data,headers,method=method),timeout=40) as response:
            result=response.read()
            return json.loads(result) if result else None

    token=request('POST','/auth/login',{'email':args.email,'password':password})['accessToken']
    previous={p['slug']:p for p in request('GET','/problems/repository')}
    new_catalog=list(exercises())
    for scenario,exercise in new_catalog:
        bundle=request('POST','/admin/test-bundles',{'tests':[{'input':i,'expected':o} for i,o in exercise['hidden']]})['id']
        projects=exercise['variants']; base=projects['FASTAPI']
        metadata={'slug':scenario.slug,'repositoryName':scenario.title,'statementMd':exercise['statement'],'difficulty':exercise['difficulty'],
                  'visibility':'PUBLIC','entrypoint':base['entrypoint'],'editablePaths':base['editablePaths'],'restrictedPaths':base['restrictedPaths'],
                  'publicTests':[{'input':i,'expected':o} for i,o in exercise['public']],'hiddenBundleId':bundle,'executionSeconds':6,
                  'aiEnabled':True,'aiRequestAllowance':3,'seededBugCount':exercise['bug_count'],'estimatedMinutes':exercise['minutes'],
                  'variants':{name:{key:project[key] for key in ('entrypoint','editablePaths','restrictedPaths')} for name,project in projects.items()}}
        archive=io.BytesIO()
        with zipfile.ZipFile(archive,'w',zipfile.ZIP_DEFLATED) as zipped:
            for path,content in base['files'].items():zipped.writestr(path,content)
            for framework,project in projects.items():
                for path,content in project['files'].items():zipped.writestr(f'{framework}/{path}',content)
        boundary=uuid.uuid4().hex
        body=(f'--{boundary}\r\nContent-Disposition: form-data; name="metadata"\r\nContent-Type: application/json\r\n\r\n'.encode()+json.dumps(metadata).encode()+
              f'\r\n--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="repository.zip"\r\nContent-Type: application/zip\r\n\r\n'.encode()+archive.getvalue()+f'\r\n--{boundary}--\r\n'.encode())
        existing=previous.get(scenario.slug)
        request('PUT' if existing else 'POST','/repositories/'+existing['id'] if existing else '/repositories',raw=body,content_type=f'multipart/form-data; boundary={boundary}')
        print(f'Published {scenario.title}',flush=True)

    published={p['slug']:p for p in request('GET','/problems/repository')}
    for scenario,exercise in new_catalog:
        item=published[scenario.slug]
        assert item['framework_count']==3 and item['seeded_bug_count']==5 and item['public_test_count']==2,item
        frameworks=request('GET','/workspaces/frameworks?problemId='+item['id'])
        assert set(frameworks)==set(exercise['variants']),frameworks
    if args.replace_existing:
        for slug in sorted(PREVIOUS_SLUGS & previous.keys()):
            request('DELETE','/problems/'+previous[slug]['id'])
            print(f'Removed {previous[slug]["repository_name"]} from the public catalog',flush=True)
        remaining={p['slug'] for p in request('GET','/problems/repository')}
        assert not PREVIOUS_SLUGS & remaining,remaining
        assert {s.slug for s,_ in new_catalog}<=remaining,remaining
    print('Catalog verified: three framework variants for each replacement challenge.',flush=True)


if __name__=='__main__':main()
