import { useCallback, useEffect, useMemo, useState } from 'react';
import CodeMirror from '@uiw/react-codemirror';
import { cpp } from '@codemirror/lang-cpp';
import { java } from '@codemirror/lang-java';
import { python } from '@codemirror/lang-python';
import { oneDark } from '@codemirror/theme-one-dark';
import { EditorState } from '@codemirror/state';
import { indentUnit } from '@codemirror/language';
import { EditorView, keymap } from '@codemirror/view';
import { usePreferences } from './preferences';
import { indentWithTab } from '@codemirror/commands';

type Problem = { id: string; slug: string; statement_md: string; question_type?: string; category?: string; difficulty?: string; mcq_options?: string[] | string; mcq_multiple?: boolean;starter_code?:string|Record<string,string>;topic_tags?:string;limits_json?:string };
type Submission = { contest_id?:string|null; id: string; problem_id: string; submitted_at: string; state: string; verdict: string | null; language_profile: string; passed_tests?: number | null; total_tests?: number | null; failed_test_case?: number | null; source_code?: string };
type Run = { id: string; state: string; verdict?: string | null; input_text?: string; expected_text?: string | null; actual_output?: string | null; error_output?: string | null };
type Testcase = { key: number; input: string; expected: string; run?: Run; error?: string };
type Api = (path: string, options?: RequestInit) => Promise<any>;
const starter: Record<string, string> = {
  'cpp20-gcc': '#include <bits/stdc++.h>\nusing namespace std;\n\nint main() {\n    ios::sync_with_stdio(false);\n    cin.tie(nullptr);\n\n    return 0;\n}\n',
  'c17-gcc': '#include <stdio.h>\n\nint main(void) {\n    // Read input and print your answer.\n    return 0;\n}\n',
  java21: 'import java.util.*;\n\npublic class Main {\n    public static void main(String[] args) {\n        Scanner in = new Scanner(System.in);\n        // Read input and print your answer.\n    }\n}\n',
  python3: '# Read input and print your answer.\n\n',
};
const draftKey = (id: string, lang: string,owner:string,contest:string|null) => `judge-draft:${owner}:${contest||'practice'}:${id}:${lang}`;
const verdictClass = (value?: string | null) => value === 'ACCEPTED' || value === 'EXECUTED' ? 'good' : value ? 'bad' : 'waiting';
const label = (value?: string | null) => value ? value.toLowerCase().split('_').map(word=>word[0].toUpperCase()+word.slice(1)).join(' ') : 'Judging';
const languageName = (value: string) => ({'cpp20-gcc':'C++20','c17-gcc':'C17',java21:'Java 21',python3:'Python 3'}[value] || value);
const CODE_EDITOR_SETUP = {lineNumbers:true,foldGutter:true,highlightActiveLine:true};
function inlineCode(value:string) {
  return value.split('`').map((part,index)=>index%2 ? <code key={index}>{part}</code> : part);
}
function statementSections(value:string) {
  const sections:{title:string;body:string}[]=[];
  let current={title:'Problem',body:''};
  for (const line of value.split(/\r?\n/)) {
    const heading=line.match(/^##\s+(.+)$/);
    if (heading) { if (current.body.trim()) sections.push(current); current={title:heading[1],body:''}; }
    else current.body+=line+'\n';
  }
  if (current.body.trim()) sections.push(current);
  return sections;
}
function examplesFromStatement(value:string) {
  return value.split(/^###\s+Example[^\n]*\n/gm).slice(1).map((block,index)=>{
    const field=(name:'Input'|'Output')=>{
      const regex=new RegExp(`^[ \\t]*(?:\\*\\*)?${name}(?:\\*\\*)?[ \\t]*:?[ \\t]*(.*?)(?=^[ \\t]*(?:\\*\\*)?(?:Input|Output)(?:\\*\\*)?[ \\t]*:?|^##\\s+|(?![\\s\\S]))`,'ims');
      const match=block.match(regex);
      if(!match)return null;
      return match[1].replace(/```[^\n]*\r?\n?/g,'').replace(/```/g,'').trim().replace(/^`([\s\S]*)`$/,'$1').trim();
    };
    const input=field('Input');
    const output=field('Output');
    return input!=null && output!=null ? {name:`Case ${index+1}`,input:input+'\n',expected:output+'\n'} : null;
  }).filter((item):item is {name:string;input:string;expected:string}=>item!==null);
}
export function Statement({value}:{value:string}) {
  return <div className="statement-sections">{statementSections(value).map((section,index)=><section key={index} className="statement-section"><h2>{section.title}</h2>{section.body.trim().split(/\n\s*\n/).map((block,i)=>{
    const lines=block.trim().split('\n');
    const fenced=block.trim().match(/^```[^\n]*\n([\s\S]*?)\n```$/);if(fenced)return <pre className="statement-code" key={i}>{fenced[1]}</pre>;
    if(lines.every(line=>/^\s*-\s+/.test(line)))return <ul key={i} className="statement-list">{lines.map((line,j)=><li key={j}>{inlineCode(line.replace(/^\s*-\s+/,''))}</li>)}</ul>;
    return <div key={i} className={lines.some(line=>/^###\s+Example/.test(line))?'example-card':'statement-block'}>{lines.map((line,j)=>{
      const example=line.match(/^###\s+(.+)$/);
      const field=line.match(/^(?:\*\*)?(Input|Output)(?:\*\*)?:?\s*(.*)$/);
      const image=line.trim().match(/^!\[([^\]]{0,160})\]\((data:image\/(?:png|jpeg);base64,[A-Za-z0-9+/=]+)\)$/);
      if(image)return <img key={j} src={image[2]} alt={image[1]} className="statement-image" loading="lazy"/>;
      return example?<h3 key={j}>{example[1]}</h3>:field?<p key={j} className="example-field"><strong>{field[1]}</strong><span>{inlineCode(field[2])}</span></p>:<p key={j}>{inlineCode(line)}</p>;
    })}</div>;
  })}</section>)}</div>;
}

type WorkspaceProps={problem:Problem;contestId:string|null;canRun:boolean;api:Api;onBack:()=>void;draftOwner?:string};
export default function SolveWorkspace(props:WorkspaceProps) {
  return props.problem.question_type==='MCQ' ? <McqWorkspace {...props}/> : <CodingWorkspace {...props}/>;
}

function CodingWorkspace({problem,contestId,canRun,api,onBack,draftOwner='anonymous'}:WorkspaceProps) {
  const {preferences,editorTheme}=usePreferences();
  const starters=useMemo(()=>{try{return {...starter,...(typeof problem.starter_code==='string'?JSON.parse(problem.starter_code):problem.starter_code||{})};}catch{return starter;}},[problem.starter_code]);
  const [language,setLanguage] = useState<string>(preferences.defaultLanguage);
  const [source,setSource] = useState(() => localStorage.getItem(draftKey(problem.id,preferences.defaultLanguage,draftOwner,contestId)) ?? starters[preferences.defaultLanguage]);
  const onEditorChange=useCallback((value:string)=>setSource(value),[]);
  const [tab,setTab] = useState<'description'|'testcase'|'submissions'|'submission'>('description');
  const examples=useMemo(()=>examplesFromStatement(problem.statement_md),[problem.statement_md]);
  const [cases,setCases] = useState<Testcase[]>(()=>(examples.length ? examples : [{input:'',expected:''}]).slice(0,5).map((item,key)=>({key,input:item.input,expected:item.expected})));
  const [activeCase,setActiveCase] = useState(0);
  const active=cases[activeCase];
  const [submissions,setSubmissions] = useState<Submission[]>([]);
  const [opened,setOpened] = useState<Submission|null>(null);
  const [busy,setBusy] = useState(false);
  const [notice,setNotice] = useState('');
  const extensions = useMemo(() => [language === 'python3' ? python() : language === 'java21' ? java() : cpp(), keymap.of([indentWithTab]),indentUnit.of('    '),EditorState.tabSize.of(4),...(preferences.wordWrap?[EditorView.lineWrapping]:[])], [language,preferences.wordWrap]);
  useEffect(() => { localStorage.setItem(draftKey(problem.id,language,draftOwner,contestId),source); },[problem.id,language,source,draftOwner,contestId]);
  useEffect(() => { setLanguage(preferences.defaultLanguage); setSource(localStorage.getItem(draftKey(problem.id,preferences.defaultLanguage,draftOwner,contestId)) ?? starters[preferences.defaultLanguage]);setTab('description');setOpened(null); },[problem.id,draftOwner,contestId]);
  async function refreshSubmissions() {
    if (!canRun) return;
    try { const rows:Submission[] = await api('/submissions'); setSubmissions(rows.filter(row => row.problem_id === problem.id && (row.contest_id||null)===contestId)); }
    catch (error) { setNotice(String(error)); }
  }
  useEffect(() => { if (canRun) void refreshSubmissions(); },[canRun,problem.id]);
  useEffect(() => { if (tab !== 'submissions' || !canRun) return; const timer = window.setInterval(() => void refreshSubmissions(),3000); return () => window.clearInterval(timer); },[tab,canRun,problem.id]);
  const pending=cases.filter(item=>item.run && item.run.state!=='FINISHED').map(item=>item.run!.id).join('|');
  useEffect(() => {
    if (!pending) return;
    const ids=pending.split('|');
    const timer=window.setInterval(() => { void Promise.all(ids.map(async id=>{
      try { const result:Run=await api(`/runs/${id}`); setCases(old=>old.map(item=>item.run?.id===id ? {...item,run:result} : item)); }
      catch (error) { setCases(old=>old.map(item=>item.run?.id===id ? {...item,run:undefined,error:String(error)} : item)); }
    })); },1400);
    return () => window.clearInterval(timer);
  },[pending]);
  function selectLanguage(value:string) { setLanguage(value); setSource(localStorage.getItem(draftKey(problem.id,value,draftOwner,contestId)) ?? starters[value]); }
  function updateCase(field:'input'|'expected',value:string) { setCases(old=>old.map((item,index)=>index===activeCase ? {...item,[field]:value,run:undefined,error:undefined} : item)); }
  function addCase() { if (cases.length>=5) return; setCases(old=>[...old,{key:Math.max(...old.map(item=>item.key))+1,input:'',expected:''}]); setActiveCase(cases.length); }
  function removeCase() { if (cases.length<=1) return; setCases(old=>old.filter((_,index)=>index!==activeCase)); setActiveCase(Math.max(0,activeCase-1)); }
  function restoreSubmission() {
    if (!opened?.source_code) return;
    setLanguage(opened.language_profile);
    setSource(opened.source_code);
    setNotice('Submitted code copied to the editor.');
  }
  async function openSubmission(row:Submission) {
    try { setOpened(await api(`/submissions/${row.id}`)); setTab('submission'); }
    catch (error) { setNotice(String(error)); }
  }
  async function execute(mode:'run'|'submit') {
    if (!canRun) { setNotice('Sign in to run or submit code.'); return; }
    if (!source.trim()) { setNotice('Write a solution first.'); return; }
    if (new Blob([source]).size>65536) { setNotice('Source code must be under 64 KB.'); return; }
    setBusy(true); setNotice('');
    try {
      if (mode === 'run') {
        setCases(old=>old.map(item=>({...item,run:undefined,error:undefined})));
        setTab('testcase');
        await Promise.all(cases.map(async item=>{
          try {
            const data=await api('/runs',{method:'POST',body:JSON.stringify({problemId:problem.id,contestId,languageProfile:language,sourceCode:source,input:item.input,expected:item.expected})});
            setCases(old=>old.map(row=>row.key===item.key ? {...row,run:{id:data.runId,state:'QUEUED'},error:undefined} : row));
          } catch (error) { setCases(old=>old.map(row=>row.key===item.key ? {...row,error:String(error)} : row)); }
        }));
      } else {
        await api('/submissions',{method:'POST',headers:{'Idempotency-Key':crypto.randomUUID()},body:JSON.stringify({contestId,problemId:problem.id,languageProfile:language,sourceCode:source})});
        setTab('submissions'); await refreshSubmissions(); setNotice('Submission queued for official judging.');
      }
    } catch (error) { setNotice(String(error)); } finally { setBusy(false); }
  }
  return <div className="solve-workspace">
    <section className="workspace-left">
      <div className="workspace-tabs" role="tablist" aria-label="Problem workspace">
        <button className={tab==='description'?'selected':''} onClick={()=>setTab('description')}>▤ <span>Description</span></button>
        <button className={tab==='testcase'?'selected':''} onClick={()=>setTab('testcase')}>▣ <span>Testcase</span></button>
        <button className={tab==='submissions'?'selected':''} onClick={()=>{setTab('submissions');void refreshSubmissions();}}>◷ <span>Submissions</span></button>
        {opened && <button className={tab==='submission'?'selected':''} onClick={()=>setTab('submission')}>⌕ <span>Submission</span></button>}
      </div>
      <div className="workspace-left-body">
        {tab==='description' && <div className="workspace-description"><button className="workspace-back" onClick={onBack}>{contestId?'← Back to contest problems':'← All problems'}</button><h1>{problem.slug.split('-').map(word=>word[0]?.toUpperCase()+word.slice(1)).join(' ')}</h1><Statement value={problem.statement_md}/></div>}
        {tab==='submissions' && <div className="workspace-submissions"><div className="workspace-section-title"><h2>My submissions</h2><button onClick={()=>void refreshSubmissions()}>Refresh</button></div>{!canRun ? <div className="workspace-empty">Sign in to view your submissions.</div> : submissions.length===0 ? <div className="workspace-empty">No submissions for this problem yet.</div> : <div className="submission-list">{submissions.map(row=><button key={row.id} className={'submission-row '+(opened?.id===row.id?'active':'')} onClick={()=>void openSubmission(row)}><span className={'status-mark '+verdictClass(row.verdict)}>{row.verdict==='ACCEPTED'?'✓':row.verdict?'×':'…'}</span><span><strong className={verdictClass(row.verdict)}>{label(row.verdict)}</strong><small>{new Date(row.submitted_at).toLocaleString()} · {languageName(row.language_profile)}</small></span><span className="submission-arrow">›</span></button>)}</div>}</div>}
        {tab==='submission' && opened && <div className="workspace-submissions submission-view"><div className="workspace-section-title"><h2>Submission details</h2><span className={'result-pill '+verdictClass(opened.verdict)}>{label(opened.verdict)}</span></div><p className="submission-summary">{opened.passed_tests!=null ? `${opened.passed_tests} / ${opened.total_tests} test cases passed` : 'Judging in progress'}</p>{opened.verdict==='WRONG_ANSWER' && opened.failed_test_case!=null && <div className="failed-test-case" role="status"><strong>Wrong Answer</strong><span>Failed on test case {opened.failed_test_case}</span></div>}<button className="restore-code" onClick={restoreSubmission}>Use code in editor →</button><div className="submitted-code-head">Submitted code · {languageName(opened.language_profile)}</div><CodeMirror value={opened.source_code ?? ''} theme={editorTheme==='dark'?oneDark:'light'} extensions={[opened.language_profile==='python3'?python():opened.language_profile==='java21'?java():cpp()]} editable={false} basicSetup={{lineNumbers:true,foldGutter:false}}/></div>}
        {tab==='testcase' && <div className="workspace-testcase">
          <div className="workspace-section-title"><h2>Testcases</h2></div>
          <div className="example-tabs" aria-label="Testcases">{cases.map((item,index)=><button key={item.key} className={(activeCase===index?'selected ':'')+(item.error?'bad':verdictClass(item.run?.verdict))} onClick={()=>setActiveCase(index)}>Case {index+1}{item.run?.state==='FINISHED' ? item.run.verdict==='ACCEPTED'||item.run.verdict==='EXECUTED'?' ✓':' ×' : item.error?' ×':''}</button>)}<button className="add-case" disabled={cases.length>=5} onClick={addCase}>+ Add case</button></div>
          <div className="case-controls"><span>Case {activeCase+1} of {cases.length}</span><button disabled={cases.length<=1} onClick={removeCase}>Remove case</button></div>
          <label>Input<textarea aria-label="Testcase input" value={active.input} onChange={event=>updateCase('input',event.target.value)} placeholder="Enter input for your program"/></label>
          <label>Expected output <span className="optional">optional</span><textarea aria-label="Expected output" value={active.expected} onChange={event=>updateCase('expected',event.target.value)} placeholder="Enter the expected result"/></label>
          {active.error && <div className="case-error" role="alert">{active.error}</div>}
          {active.run && <div className={'run-result '+verdictClass(active.run.verdict)}><div className="run-result-head"><strong>{active.run.state==='FINISHED'?label(active.run.verdict):'Running your code…'}</strong><span>{active.run.state==='FINISHED'?'Finished':'Queued'}</span></div>{active.run.state==='FINISHED' && <><div className="output-label">Your output</div><pre>{active.run.actual_output || '(no output)'}</pre>{active.run.expected_text && <><div className="output-label">Expected output</div><pre>{active.run.expected_text}</pre></>}{active.run.error_output && <><div className="output-label">Compiler / runtime message</div><pre>{active.run.error_output}</pre></>}</>}</div>}
        </div>}
      </div>
    </section>
    <section className="workspace-right"><div className="code-panel-head"><div><span className="editor-symbol">⌘</span><strong>Code</strong></div><div className="code-head-actions"><button className="reset-code" onClick={()=>{setSource(starters[language]);setNotice('');}}>↺ Reset code</button><select aria-label="Language" value={language} onChange={event=>selectLanguage(event.target.value)}><option value="cpp20-gcc">C++20</option><option value="c17-gcc">C17</option><option value="java21">Java 21</option><option value="python3">Python 3</option></select></div></div><div className="workspace-editor" onKeyDownCapture={event=>{if((event.ctrlKey||event.metaKey)&&!event.shiftKey&&event.key==="'"){event.preventDefault();void execute('run');}else if((event.ctrlKey||event.metaKey)&&event.key==='Enter'){event.preventDefault();void execute('submit');}else if((event.ctrlKey||event.metaKey)&&event.key.toLowerCase()==='s'){event.preventDefault();setNotice('Draft saved in this browser.');}}}><CodeMirror value={source} onChange={onEditorChange} theme={editorTheme==='dark'?oneDark:'light'} extensions={extensions} height="100%" basicSetup={CODE_EDITOR_SETUP}/></div><div className="workspace-actions"><span><kbd>Ctrl + '</kbd> Run <span className="shortcut-separator">·</span> <kbd>Ctrl + Enter</kbd> Submit</span><div><button className="run-button" disabled={busy} onClick={()=>void execute('run')}>▶ Run</button><button className="submit-button" disabled={busy} onClick={()=>void execute('submit')}>{busy?'Working…':'Submit'}</button></div></div>{notice && <div className="workspace-notice" role="status">{notice}</div>}</section>
  </div>;
}

function McqWorkspace({problem,contestId,canRun,api,onBack}:WorkspaceProps) {
  const [selected,setSelected]=useState<number[]>([]);
  const [result,setResult]=useState<boolean|null>(null);
  const [busy,setBusy]=useState(false);
  const [notice,setNotice]=useState('');
  const options=useMemo(()=>{
    if(Array.isArray(problem.mcq_options))return problem.mcq_options;
    if(typeof problem.mcq_options==='string')try{return JSON.parse(problem.mcq_options) as string[];}catch{return [] as string[];}
    return [] as string[];
  },[problem.mcq_options]);
  async function submitAnswer(){
    if(!canRun){setNotice('Sign in to submit an answer.');return;}
    if(!selected.length){setNotice('Select an answer first.');return;}
    setBusy(true);setNotice('');setResult(null);
    try{
      const response=await api(`/problems/mcq/${encodeURIComponent(problem.slug)}/answer`,{method:'POST',body:JSON.stringify({selectedOptions:selected,problemId:problem.id,...(contestId?{contestId}:{})})});
      setResult(typeof response.correct==='boolean'?response.correct:null);
      if(response.accepted)setNotice('Answer saved.');
    }catch(error){setNotice(error instanceof Error?error.message:String(error));}
    finally{setBusy(false);}
  }
  return <div className="mcq-workspace">
    <section className="panel mcq-question">
      <button className="workspace-back" onClick={onBack}>{contestId?'← Back to contest problems':'← Back to problems'}</button>
      <div className="mcq-meta"><span>{problem.category||'MCQ'}</span>{problem.difficulty&&<span>{problem.difficulty}</span>}</div>
      <h1>{problem.slug.split('-').map(word=>word[0]?.toUpperCase()+word.slice(1)).join(' ')}</h1>
      <Statement value={problem.statement_md}/>
    </section>
    <section className="panel mcq-options-panel">
      <div className="workspace-section-title"><h2>Choose your answer</h2><span>{problem.category||'MCQ'}</span></div>
      <p className="mcq-instruction">Select one or more options, then submit your answer.</p>
      {options.map((option,index)=><label className={'mcq-option '+(selected.includes(index)?'selected':'')} key={index}>
        <input type={problem.mcq_multiple?'checkbox':'radio'} name="mcq-answer" checked={selected.includes(index)} onChange={()=>{setSelected(current=>problem.mcq_multiple?(current.includes(index)?current.filter(value=>value!==index):[...current,index]):[index]);setResult(null);}}/>
        <span className="mcq-option-letter">{String.fromCharCode(65+index)}</span><span>{option}</span>
      </label>)}
      <button className="primary mcq-submit" disabled={busy} onClick={()=>void submitAnswer()}>{busy?'Checking…':'Submit answer'}</button>
      {result!==null&&<div className={'mcq-result '+(result?'good':'bad')} role="status">{result?'Correct answer':'That answer is not correct. Try again.'}</div>}
      {notice&&<div className="message" role="alert">{notice}</div>}
    </section>
  </div>;
}
