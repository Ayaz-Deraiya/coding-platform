"""Validate every replacement project using the judge image's runtime dependencies."""
import concurrent.futures
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

from production_repository_examples import exercises
from repository_practice_examples import mutate


JAVA='/usr/lib/jvm/java-21-openjdk-amd64/bin/java'
JAVAC='/usr/lib/jvm/java-21-openjdk-amd64/bin/javac'
JARS='/usr/share/online-judge/spring/*'
PYTHON_BATCH='''import io, json, runpy, sys
from contextlib import redirect_stdout
for line in sys.stdin.readlines():
    previous = sys.stdin
    sys.stdin = io.StringIO(line)
    result = io.StringIO()
    try:
        with redirect_stdout(result): runpy.run_path('main.py', run_name='__main__')
    finally:
        sys.stdin = previous
    print(json.dumps(json.loads(result.getvalue()), separators=(',', ':')))
'''
JAVA_BATCH='''import java.io.*;
import java.nio.charset.StandardCharsets;
class BatchRunner {
    public static void main(String[] args) throws Exception {
        var stdin = System.in;
        var stdout = System.out;
        var stderr = System.err;
        var lines = new BufferedReader(new InputStreamReader(stdin, StandardCharsets.UTF_8));
        for (String line; (line = lines.readLine()) != null;) {
            var out = new ByteArrayOutputStream();
            try {
                System.setIn(new ByteArrayInputStream(line.getBytes(StandardCharsets.UTF_8)));
                System.setOut(new PrintStream(out));
                Main.main(new String[0]);
            } finally {
                System.setIn(stdin); System.setOut(stdout); System.setErr(stderr);
            }
            stdout.println(out.toString(StandardCharsets.UTF_8).strip());
        }
    }
}
'''


def execute(command, directory, input_text=None, check=True):
    environment={**os.environ,'NODE_PATH':'/usr/share/online-judge/node/node_modules'}
    result=subprocess.run(command,cwd=directory,input=input_text,text=True,capture_output=True,timeout=90,env=environment)
    if check and result.returncode:
        raise RuntimeError(f'{command[0]} exit {result.returncode}\n{result.stdout[-2500:]}\n{result.stderr[-2500:]}')
    return result


def write(directory, sources):
    for name, content in sources.items():
        path=directory/name
        path.parent.mkdir(parents=True,exist_ok=True)
        path.write_text(content,encoding='utf-8')


def run(framework,sources,requests,scenario,native=False):
    with tempfile.TemporaryDirectory() as temp:
        directory=Path(temp)
        write(directory,sources)
        data=''.join(item[0] for item in requests)
        if framework=='FASTAPI':
            command=[sys.executable,'-c',PYTHON_BATCH]
            tests=[sys.executable,'-m','pytest','-q','tests/test_repository.py']
        elif framework=='EXPRESS':
            batch=f'''const fs = require('node:fs');
const mocks = require('node-mocks-http');
const router = require('./src/routes/{scenario.domain}.route');
for (const line of fs.readFileSync(0,'utf8').trim().split('\\n')) {{
  const req = mocks.createRequest({{method:'POST',url:'{scenario.endpoint}',body:JSON.parse(line)}});
  const res = mocks.createResponse();
  router.handle(req,res,error=>{{if(error)throw error;}});
  if(res.statusCode!==200) throw Error('Unexpected status '+res.statusCode);
  console.log(JSON.stringify(res._getJSONData()));
}}
'''
            command=['/usr/bin/node','-e',batch]
            tests=['/usr/bin/node','tests/repository.test.js']
        else:
            (directory/'BatchRunner.java').write_text(JAVA_BATCH,encoding='utf-8')
            classes=directory/'classes'; classes.mkdir()
            compile=[JAVAC,'-encoding','UTF-8','-proc:none','-cp',JARS,'-d',str(classes)]
            execute(compile+[str(p) for p in directory.rglob('*.java')],directory)
            classpath=f'{classes}:{JARS}'
            command=[JAVA,'-Xmx256m','-XX:ActiveProcessorCount=1','-cp',classpath,'BatchRunner']
            tests=[JAVA,'-Xmx256m','-XX:ActiveProcessorCount=1','-cp',classpath,'org.junit.platform.console.ConsoleLauncher','execute','--disable-banner','--select-class=RepositoryTests']
        result=execute(command,directory,data)
        values=[json.loads(line) for line in result.stdout.splitlines() if line.strip()]
        if len(values)!=len(requests):raise AssertionError((scenario.slug,framework,len(values),len(requests)))
        if native:execute(tests,directory)
        return values


def validate(task):
    scenario,exercise,framework,project=task
    cases=exercise['public']+exercise['hidden']
    expected=[json.loads(out) for _,out in cases]
    correct=run(framework,project['reference'],cases,scenario,native=True)
    assert correct==expected,(scenario.slug,framework,'correct',correct,expected)
    starter=run(framework,project['files'],exercise['public'],scenario)
    assert starter!=expected[:2],(scenario.slug,framework,'starter passes all public tests')
    for index,defect in enumerate(project['defects']):
        case=exercise['hidden'][index:index+1]
        actual=run(framework,mutate(project['reference'],[defect]),case,scenario)
        assert actual!=[json.loads(case[0][1])],(scenario.slug,framework,'undetected defect',index+1)
    print(f'PASS {scenario.title} / {framework}: 12 correct cases, 5 independently detected regressions, public suite passed',flush=True)


if __name__=='__main__':
    tasks=[(s,e,framework,project) for s,e in exercises() for framework,project in e['variants'].items() if len(sys.argv)==1 or framework in sys.argv[1:]]
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
        list(pool.map(validate,tasks))
