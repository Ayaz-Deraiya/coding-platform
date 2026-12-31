import { useEffect, useState } from 'react';

type Api=(path:string,options?:RequestInit)=>Promise<any>;
type PublicTest={input:string;expected:string};
const frameworkEntries={FASTAPI:'main.py',SPRING_BOOT:'Main.java',EXPRESS:'main.js'};
const frameworkNames={FASTAPI:'FastAPI (Python)',SPRING_BOOT:'Spring Boot (Java)',EXPRESS:'Express (JavaScript)'};
type Framework=keyof typeof frameworkEntries;
const lines=(value:string)=>value.split('\n').map(item=>item.trim()).filter(Boolean);

export default function RepositoryAuthor({api,maker,editing,onSaved}:{api:Api;maker:boolean;editing:string|null;onSaved:()=>void}) {
  const [slug,setSlug]=useState('');
  const [name,setName]=useState('');
  const [statement,setStatement]=useState('');
  const [difficulty,setDifficulty]=useState('MEDIUM');
  const [seededBugCount,setSeededBugCount]=useState(6);
  const [estimatedMinutes,setEstimatedMinutes]=useState(45);
  const [visibility,setVisibility]=useState(maker?'PRIVATE':'PUBLIC');
  const [frameworkEditable,setFrameworkEditable]=useState<Record<Framework,string>>({FASTAPI:'service.py',SPRING_BOOT:'Service.java',EXPRESS:'service.js'});
  const [frameworkRestricted,setFrameworkRestricted]=useState<Record<Framework,string>>({FASTAPI:'main.py\nREADME.md',SPRING_BOOT:'Main.java\nREADME.md',EXPRESS:'main.js\nREADME.md'});
  const [seconds,setSeconds]=useState(5);
  const [aiEnabled,setAiEnabled]=useState(false);
  const [aiAllowance,setAiAllowance]=useState(3);
  const [publicTests,setPublicTests]=useState<PublicTest[]>([{input:'',expected:''}]);
  const [archive,setArchive]=useState<File|null>(null);
  const [hidden,setHidden]=useState<File|null>(null);
  const [bundleId,setBundleId]=useState('');
  const [busy,setBusy]=useState(false);
  const [notice,setNotice]=useState('');

  useEffect(()=>{
    if(!editing)return;
    void api(`/repositories/${editing}`).then(value=>{
      setSlug(value.slug);setName(value.repository_name);setStatement(value.statement_md);setDifficulty(value.difficulty);setVisibility(value.visibility);
      setPublicTests(JSON.parse(value.public_tests));setSeconds(value.execution_seconds);setBundleId(value.hidden_bundle_id);
      setSeededBugCount(value.seeded_bug_count||6);setEstimatedMinutes(value.estimated_minutes||45);setAiEnabled(value.ai_enabled);setAiAllowance(Math.min(3,value.ai_request_allowance||3));
      if(value.variants){const variants=JSON.parse(value.variants);for(const key of Object.keys(frameworkEntries) as Framework[]){if(variants[key]){setFrameworkEditable(previous=>({...previous,[key]:variants[key].editablePaths.join('\n')}));setFrameworkRestricted(previous=>({...previous,[key]:variants[key].restrictedPaths.join('\n')}));}}}
    }).catch(error=>setNotice(String(error)));
  },[editing]);

  async function save(){
    if(!archive||!slug.trim()||!name.trim()||!statement.trim()||(!hidden&&!bundleId)){setNotice('Complete the repository, question and evaluation fields.');return;}
    setBusy(true);setNotice('');
    try {
      let bundle=bundleId;
      if(hidden){const upload=new FormData();upload.append('file',hidden);const result=await api(maker?'/question-bank/test-bundles/zip':'/admin/test-bundles/zip',{method:'POST',body:upload});bundle=result.id;setBundleId(bundle);setHidden(null);}
      const variants=Object.fromEntries((Object.keys(frameworkEntries) as Framework[]).map(key=>[key,{entrypoint:frameworkEntries[key],editablePaths:lines(frameworkEditable[key]),restrictedPaths:lines(frameworkRestricted[key])}]));
      const values={slug,repositoryName:name,statementMd:statement,difficulty,visibility:maker?'PRIVATE':visibility,entrypoint:'main.py',editablePaths:lines(frameworkEditable.FASTAPI),restrictedPaths:lines(frameworkRestricted.FASTAPI),publicTests,hiddenBundleId:bundle,executionSeconds:seconds,aiEnabled,aiRequestAllowance:aiEnabled?aiAllowance:0,seededBugCount,estimatedMinutes,variants};
      const upload=new FormData();upload.append('metadata',new Blob([JSON.stringify(values)],{type:'application/json'}));upload.append('file',archive);
      await api(editing?`/repositories/${editing}`:'/repositories',{method:editing?'PUT':'POST',body:upload});
      setNotice('Code debugging question published.');onSaved();
    }catch(error){setNotice(String(error));}finally{setBusy(false);}
  }

  return <section className="panel admin-card assessment-wizard"><h2>{editing?'Edit code debugging question':'Create code debugging question'}</h2>
    {notice&&<div role="status" className="message">{notice}</div>}
    <label>Debugging project name<input value={name} onChange={e=>setName(e.target.value)}/></label><label>Question slug<input disabled={!!editing} value={slug} onChange={e=>setSlug(e.target.value)}/></label>
    <label>Problem statement and expected behavior<textarea value={statement} onChange={e=>setStatement(e.target.value)} rows={6}/></label>
    <div className="admin-field-row"><label>Difficulty<select value={difficulty} onChange={e=>setDifficulty(e.target.value)}><option>EASY</option><option>MEDIUM</option><option>HARD</option></select></label><label>Visibility<select value={visibility} disabled={maker} onChange={e=>setVisibility(e.target.value)}><option>PUBLIC</option><option>PRIVATE</option></select></label></div>
    <div className="admin-field-row"><label>Seeded bugs (5–10)<input type="number" min="5" max="10" value={seededBugCount} onChange={e=>setSeededBugCount(Number(e.target.value))}/></label><label>Suggested duration (minutes)<input type="number" min="5" max="180" value={estimatedMinutes} onChange={e=>setEstimatedMinutes(Number(e.target.value))}/></label></div><label>Code debugging project ZIP<input type="file" accept=".zip,application/zip" onChange={e=>setArchive(e.target.files?.[0]||null)}/></label>
    <p className="admin-help">Upload one ZIP containing FASTAPI/, SPRING_BOOT/ and EXPRESS/ project folders. Each must implement the same JSON request and response contract through its fixed judge entrypoint. Include at most 200 UTF-8 text files and keep the ZIP under 3 MB.</p>
    {(Object.keys(frameworkEntries) as Framework[]).map(key=><div className="admin-card" key={key}><h3>{frameworkNames[key]}</h3><p className="admin-help">Entrypoint: {key}/{frameworkEntries[key]}</p><label>Editable paths (relative to the framework folder, one per line)<textarea rows={3} value={frameworkEditable[key]} onChange={e=>setFrameworkEditable(previous=>({...previous,[key]:e.target.value}))}/></label><label>Restricted paths<textarea rows={2} value={frameworkRestricted[key]} onChange={e=>setFrameworkRestricted(previous=>({...previous,[key]:e.target.value}))}/></label></div>)}
    <label>Time limit per test (seconds)<input type="number" min="1" max="15" value={seconds} onChange={e=>setSeconds(Number(e.target.value))}/></label>
    <label className="assessment-check"><input type="checkbox" checked={aiEnabled} onChange={e=>setAiEnabled(e.target.checked)}/> Allow AI assistance</label>
    {aiEnabled&&<label>AI hints per minute<input type="number" min="1" max="3" value={aiAllowance} onChange={e=>setAiAllowance(Number(e.target.value))}/></label>}
    <h3>Public tests</h3>{publicTests.map((test,index)=><div className="admin-field-row" key={index}><label>Input {index+1}<textarea rows={3} value={test.input} onChange={e=>setPublicTests(items=>items.map((item,i)=>index===i?{...item,input:e.target.value}:item))}/></label><label>Expected output {index+1}<textarea rows={3} value={test.expected} onChange={e=>setPublicTests(items=>items.map((item,i)=>index===i?{...item,expected:e.target.value}:item))}/></label></div>)}
    <button className="secondary" disabled={publicTests.length>=5} onClick={()=>setPublicTests(items=>[...items,{input:'',expected:''}])}>Add public test</button>
    <label>{bundleId?'Replace hidden tests ZIP (optional)':'Hidden tests ZIP (1–20 paired input/output files)'}<input type="file" accept=".zip,application/zip" onChange={e=>setHidden(e.target.files?.[0]||null)}/></label>
    <button className="primary" disabled={busy} onClick={()=>void save()}>{busy?'Publishing…':'Publish code debugging question'}</button>
  </section>;
}
