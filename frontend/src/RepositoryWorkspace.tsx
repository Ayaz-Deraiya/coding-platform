import { useEffect, useMemo, useRef, useState, type CSSProperties, type KeyboardEvent as ReactKeyboardEvent, type PointerEvent as ReactPointerEvent, type ReactNode } from 'react';
import CodeMirror from '@uiw/react-codemirror';
import { java } from '@codemirror/lang-java';
import { javascript } from '@codemirror/lang-javascript';
import { python } from '@codemirror/lang-python';
import { oneDark } from '@codemirror/theme-one-dark';
import { EditorView, keymap } from '@codemirror/view';
import { EditorState } from '@codemirror/state';
import { codeFolding, foldEffect, foldGutter, foldService, indentUnit } from '@codemirror/language';
import { indentWithTab } from '@codemirror/commands';
import { usePreferences } from './preferences';
import { Statement } from './SolveWorkspace';
import AiAssistant from './AiAssistant';
import { recoverRepositoryDraft } from './repositoryRecovery';

type Api=(path:string,options?:RequestInit)=>Promise<any>;
type Workspace={id:string;version:number;files:Record<string,string>;original:Record<string,string>;editablePaths:string[];restrictedPaths:string[];repositoryName:string;entrypoint:string;publicTests:{input:string;expected:string}[]};
type Run={id:string;state:string;verdict?:string;actual_output?:string;error_output?:string};
type Submission={id:string;state:string;verdict?:string;passed_tests?:number;total_tests?:number};
type TreeNode={name:string;path:string;children?:TreeNode[]};
type ResizeKind='explorer'|'assistant'|'output';

function importLine(text:string,path:string){
  const line=text.trimStart();
  return path.endsWith('.py')?/^(?:from\s+\S+\s+import\b|import\b)/.test(line):/^import\b/.test(line);
}
function bracketBalance(text:string,path:string){
  let balance=0,quote='',escaped=false;
  for(let index=0;index<text.length;index++){
    const character=text[index];
    if(quote){
      if(escaped)escaped=false;
      else if(character==='\\')escaped=true;
      else if(character===quote)quote='';
      continue;
    }
    if(character==='"'||character==="'"||character==='`'){quote=character;continue;}
    if(path.endsWith('.py')&&character==='#')break;
    if((path.endsWith('.js')||path.endsWith('.java'))&&character==='/'&&text[index+1]==='/')break;
    if('([{'.includes(character))balance++;
    else if(')]}'.includes(character))balance--;
  }
  return balance;
}
function importRangeAt(state:EditorState,path:string,lineStart:number){
  const first=state.doc.lineAt(lineStart);
  if(!importLine(first.text,path))return null;
  let last=first,imports=0,depth=0,continuing=false,gaps=0;
  for(let number=first.number;number<=Math.min(state.doc.lines,first.number+60);number++){
    const line=state.doc.line(number),text=line.text.trim();
    if(continuing&&number!==first.number){
      if(text){last=line;depth+=bracketBalance(text,path);continuing=depth>0||text.endsWith('\\');}
      continue;
    }
    if(importLine(line.text,path)){
      imports++;last=line;depth=bracketBalance(text,path);continuing=depth>0||text.endsWith('\\');gaps=0;continue;
    }
    if(!text||(path.endsWith('.py')?text.startsWith('#'):text.startsWith('//'))){
      if(++gaps<=2)continue;
    }
    break;
  }
  return imports>1||last.number>first.number?{from:first.from,to:last.to}:null;
}
function firstImportRange(state:EditorState,path:string){
  let blockComment=false,docstring='';
  for(let number=1;number<=Math.min(state.doc.lines,60);number++){
    const line=state.doc.line(number),text=line.text.trim();
    if(blockComment){if(text.includes('*/'))blockComment=false;continue;}
    if(docstring){if(text.includes(docstring))docstring='';continue;}
    if(!text||text.startsWith('#')||text.startsWith('//')||text.startsWith('package '))continue;
    if(text.startsWith('/*')){blockComment=!text.includes('*/');continue;}
    if(path.endsWith('.py')&&(text.startsWith('"""')||text.startsWith("'''"))){
      const marker=text.slice(0,3);
      if(!text.slice(3).includes(marker))docstring=marker;
      continue;
    }
    if(importLine(line.text,path))return importRangeAt(state,path,line.from);
    break;
  }
  return null;
}
function foldingFor(path:string){
  return codeFolding({
    preparePlaceholder(state,range){
      const first=state.doc.lineAt(range.from),last=state.doc.lineAt(range.to);
      return {imports:importLine(first.text,path),lines:last.number-first.number+1};
    },
    placeholderDOM(_view,onclick,prepared){
      const button=document.createElement('button');
      button.type='button';
      button.className='cm-foldPlaceholder cm-importFoldPlaceholder';
      button.textContent=prepared.imports?`Imports · ${prepared.lines} lines · expand`:'…';
      button.setAttribute('aria-label',prepared.imports?`Expand ${prepared.lines} collapsed import lines`:'Expand folded code');
      button.addEventListener('click',event=>{event.preventDefault();onclick(event);});
      return button;
    },
  });
}

function tree(paths:string[]):TreeNode[] {
  const root:TreeNode[]=[];
  for(const path of paths.sort()) {
    let current=root;let prefix='';const parts=path.split('/');
    for(let i=0;i<parts.length;i++) {
      const part=parts[i];prefix=prefix?`${prefix}/${part}`:part;
      let node=current.find(item=>item.name===part);
      if(!node){node={name:part,path:prefix,...(i<parts.length-1?{children:[]}:{})};current.push(node);}
      if(node.children)current=node.children;
    }
  }
  function sortNodes(nodes:TreeNode[]){
    nodes.sort((left,right)=>Number(!left.children)-Number(!right.children)||left.name.localeCompare(right.name));
    nodes.forEach(node=>{if(node.children)sortNodes(node.children);});
  }
  sortNodes(root);
  return root;
}
function canEdit(path:string,workspace:Workspace) {
  const match=(rule:string)=>rule.endsWith('/')?path.startsWith(rule):path===rule;
  return workspace.editablePaths.some(match)&&!workspace.restrictedPaths.some(match);
}
export default function RepositoryWorkspace({contestId,problemId,framework,statement,api,active,onBack}:{contestId:string|null;problemId:string;framework:string;statement:string;api:Api;active:boolean;onBack:()=>void}) {
  const {preferences,editorTheme}=usePreferences();
  const [workspace,setWorkspace]=useState<Workspace|null>(null);
  const [opened,setOpened]=useState<string[]>([]);
  const [file,setFile]=useState('');
  const [selectedCode,setSelectedCode]=useState('');
  useEffect(()=>setSelectedCode(''),[file]);
  const [search,setSearch]=useState('');
  const [closed,setClosed]=useState<Set<string>>(new Set());
  const [expanded,setExpanded]=useState<'build'|'examples'|'diff'|'statement'>('statement');
  const [outputOpen,setOutputOpen]=useState(false);
  const [notice,setNotice]=useState('');
  const [saveStatus,setSaveStatus]=useState('Loading');
  const [recoveryConflict,setRecoveryConflict]=useState(false);
  const [busy,setBusy]=useState(false);
  const [runs,setRuns]=useState<Run[]>([]);
  const [submission,setSubmission]=useState<Submission|null>(null);
  const [collapsed,setCollapsed]=useState(false);
  const [hintsCollapsed,setHintsCollapsed]=useState(false);
  const [hintsEnabled,setHintsEnabled]=useState(false);
  const [panelSizes,setPanelSizes]=useState(()=>({
    explorer:readPanelSize('repository-explorer-width',240),
    assistant:readPanelSize('repository-assistant-width',340),
    output:readPanelSize('repository-output-height',260),
  }));
  const [resizing,setResizing]=useState<ResizeKind|null>(null);
  const dirty=useRef<Record<string,string>>({});
  const version=useRef(0);
  const workspaceRef=useRef<Workspace|null>(null);
  const saving=useRef<Promise<boolean>|null>(null);
  const timer=useRef<number|null>(null);
  const conflict=useRef(false);
  const recoveryVersion=useRef(0);
  const resizeStart=useRef<{kind:ResizeKind;coordinate:number;size:number}|null>(null);

  function readPanelSize(key:string,fallback:number){
    try{const value=Number(localStorage.getItem(key));return Number.isFinite(value)&&value>0?value:fallback;}catch{return fallback;}
  }
  function beginResize(kind:ResizeKind,event:ReactPointerEvent<HTMLButtonElement>){
    event.preventDefault();
    const coordinate=kind==='output'?event.clientY:event.clientX;
    resizeStart.current={kind,coordinate,size:panelSizes[kind]};
    setResizing(kind);
  }
  function resizeByKeyboard(kind:ResizeKind,event:ReactKeyboardEvent<HTMLButtonElement>){
    const validKeys=kind==='output'?['ArrowUp','ArrowDown']:['ArrowLeft','ArrowRight'];
    if(!validKeys.includes(event.key))return;
    event.preventDefault();
    const amount=event.shiftKey?40:12;
    setPanelSizes(current=>{
      const direction=kind==='output'?(event.key==='ArrowUp'?1:-1):kind==='assistant'?(event.key==='ArrowLeft'?1:-1):(event.key==='ArrowRight'?1:-1);
      const size=kind==='output'?Math.max(140,Math.min(window.innerHeight*.7,current.output+direction*amount)):kind==='explorer'?Math.max(170,Math.min(window.innerWidth*.4,current.explorer+direction*amount)):Math.max(260,Math.min(window.innerWidth*.45,current.assistant+direction*amount));
      return {...current,[kind]:size};
    });
  }
  useEffect(()=>{
    if(!resizing)return;
    function move(event:PointerEvent){
      const start=resizeStart.current;if(!start)return;
      const delta=start.kind==='output'?start.coordinate-event.clientY:start.kind==='assistant'?start.coordinate-event.clientX:event.clientX-start.coordinate;
      setPanelSizes(current=>{
        const limits=start.kind==='output'?{min:140,max:window.innerHeight*.7}:start.kind==='explorer'?{min:170,max:window.innerWidth*.4}:{min:260,max:window.innerWidth*.45};
        const size=Math.max(limits.min,Math.min(limits.max,start.size+delta));
        return {...current,[start.kind]:size};
      });
    }
    function finish(){
      resizeStart.current=null;setResizing(null);
    }
    window.addEventListener('pointermove',move);
    window.addEventListener('pointerup',finish,{once:true});
    window.addEventListener('pointercancel',finish,{once:true});
    return()=>{window.removeEventListener('pointermove',move);window.removeEventListener('pointerup',finish);window.removeEventListener('pointercancel',finish);};
  },[resizing]);
  useEffect(()=>{
    if(resizing)return;
    try{
      localStorage.setItem('repository-explorer-width',String(panelSizes.explorer));
      localStorage.setItem('repository-assistant-width',String(panelSizes.assistant));
      localStorage.setItem('repository-output-height',String(panelSizes.output));
    }catch{}
  },[panelSizes,resizing]);

  function draftKey(id:string){return `repository-pending:${id}`;}
  function persist(id:string){try{localStorage.setItem(draftKey(id),JSON.stringify({version:conflict.current?recoveryVersion.current:version.current,files:dirty.current}));}catch{setNotice('Local storage is unavailable. Keep this workspace open until edits are saved.');}}
  useEffect(()=>{
    let disposed=false;
    async function load(){
      try{
        const result=await api('/workspaces',{method:'POST',body:JSON.stringify({contestId,problemId,framework})});
        const details:Workspace=await api(`/workspaces/${result.id}`);
        if(disposed)return;
        version.current=details.version;
        dirty.current={};conflict.current=false;setRecoveryConflict(false);
        try{const pending=JSON.parse(localStorage.getItem(draftKey(details.id))||'null');if(pending&&pending.files){const recovery=recoverRepositoryDraft(details,pending);dirty.current=recovery.files;conflict.current=recovery.conflict;recoveryVersion.current=pending.version;setRecoveryConflict(recovery.conflict);details.files={...details.files,...dirty.current};}}catch{}
        const initial=Object.keys(details.files).find(path=>canEdit(path,details)&&/(?:^|\/)service\.(?:py|js|java)$/i.test(path))||Object.keys(details.files).find(path=>canEdit(path,details))||details.entrypoint;
        workspaceRef.current=details;setWorkspace(details);setFile(initial);setOpened([initial]);setSaveStatus(Object.keys(dirty.current).length?'Recovered local edits':'Saved');
        if(conflict.current)setNotice('Recovered local edits overlap a newer workspace version. Review the files before applying them.');
        else if(Object.keys(dirty.current).length)void flush();
        else localStorage.removeItem(draftKey(details.id));
      }catch(error){setNotice(String(error));}
    }
    void load();return()=>{disposed=true;if(timer.current!==null)clearTimeout(timer.current);};
  },[contestId,problemId]);

  async function flush(applyRecovered=false):Promise<boolean>{
    if(conflict.current){if(!applyRecovered)return false;conflict.current=false;setRecoveryConflict(false);}
    if(saving.current)return saving.current;
    const current=workspaceRef.current;
    if(!current)return false;
    if(!Object.keys(dirty.current).length){setSaveStatus('Saved');return true;}
    saving.current=(async()=>{
      setSaveStatus('Saving…');
      let attempted:{path:string;content:string}|null=null;
      try{
        while(Object.keys(dirty.current).length){
          const [path,content]=Object.entries(dirty.current)[0];
          attempted={path,content};
          const result=await api(`/workspaces/${current.id}/files`,{method:'PUT',body:JSON.stringify({path,content,version:version.current})});
          version.current=result.version;
          if(dirty.current[path]===content)delete dirty.current[path];
          persist(current.id);
        }
        localStorage.removeItem(draftKey(current.id));setSaveStatus('Saved');return true;
      }catch(error){
        try{
          const server:Workspace=await api(`/workspaces/${current.id}`);
          const previousVersion=version.current;
          const acknowledged=attempted!==null&&server.version===previousVersion+1&&server.files[attempted.path]===attempted.content;
          const recovery=recoverRepositoryDraft(server,{version:acknowledged?server.version:previousVersion,files:dirty.current});
          dirty.current=recovery.files;version.current=server.version;conflict.current=recovery.conflict;setRecoveryConflict(recovery.conflict);
          const next={...server,files:{...server.files,...dirty.current}};workspaceRef.current=next;setWorkspace(next);
          if(!Object.keys(dirty.current).length){localStorage.removeItem(draftKey(current.id));setNotice('');setSaveStatus('Saved');return true;}
          if(recovery.conflict){recoveryVersion.current=previousVersion;persist(current.id);setNotice('Recovered edits overlap a newer workspace version. Review them before applying.');setSaveStatus('Recovered edits · review required');return false;}
        }catch{}
        setSaveStatus('Unsaved · local recovery');setNotice(String(error));persist(current.id);return false;
      }
      finally{saving.current=null;}
    })();
    return saving.current;
  }
  useEffect(()=>{
    function retry(){if(active&&!conflict.current&&Object.keys(dirty.current).length)void flush();}
    window.addEventListener('online',retry);const interval=window.setInterval(retry,5000);
    return()=>{window.removeEventListener('online',retry);clearInterval(interval);};
  },[active,contestId,problemId]);
  function open(path:string){setFile(path);setOpened(items=>items.includes(path)?items:[...items,path]);}
  function closeFile(path:string){
    const remaining=opened.filter(item=>item!==path);
    setOpened(remaining);
    if(file===path)setFile(remaining[remaining.length-1]||'');
  }
  function edit(path:string,content:string){
    if(!workspaceRef.current||!active||!canEdit(path,workspaceRef.current))return;
    const next={...workspaceRef.current,files:{...workspaceRef.current.files,[path]:content}};
    workspaceRef.current=next;setWorkspace(next);dirty.current[path]=content;persist(next.id);setSaveStatus('Unsaved');
    if(timer.current!==null)clearTimeout(timer.current);timer.current=window.setTimeout(()=>void flush(),600);
  }
  async function resetFile(){
    if(!workspace||!canEdit(file,workspace)||!await flush())return;
    try{const result=await api(`/workspaces/${workspace.id}/reset`,{method:'POST',body:JSON.stringify({path:file,version:version.current})});version.current=result.version;const next={...workspaceRef.current!,files:{...workspaceRef.current!.files}};if(file in workspace.original)next.files[file]=workspace.original[file];else{delete next.files[file];setOpened(items=>items.filter(item=>item!==file));setFile(workspace.entrypoint);}workspaceRef.current=next;setWorkspace(next);setSaveStatus('Saved');}catch(error){setNotice(String(error));}
  }
  async function run(){
    if(!workspace||!active||busy||!await flush())return;setExpanded('build');setOutputOpen(true);setBusy(true);setNotice('');
    try{const result=await api(`/workspaces/${workspace.id}/runs`,{method:'POST'});setRuns(result.runIds.map((id:string)=>({id,state:'QUEUED'})));}catch(error){setNotice(String(error));setBusy(false);}
  }
  async function submit(){
    if(!workspace||!active||busy||!await flush())return;setExpanded('build');setOutputOpen(true);setBusy(true);setNotice('');
    try{const result=await api(`/workspaces/${workspace.id}/submit`,{method:'POST',headers:{'Idempotency-Key':crypto.randomUUID()}});setSubmission({id:result.submissionId,state:'QUEUED'});}catch(error){setNotice(String(error));setBusy(false);}
  }
  useEffect(()=>{
    if(!runs.some(run=>run.state!=='FINISHED')&&(!submission||submission.state==='FINISHED'))return;
    const poll=window.setInterval(()=>{void (async()=>{
      try{
        const next=await Promise.all(runs.map(run=>run.state==='FINISHED'?run:api(`/runs/${run.id}`)));setRuns(next);
        const result=submission&&submission.state!=='FINISHED'?await api(`/submissions/${submission.id}`):submission;setSubmission(result);
        if(next.every(run=>run.state==='FINISHED')&&(!result||result.state==='FINISHED'))setBusy(false);
      }catch(error){setNotice(String(error));}
    })();},1800);return()=>clearInterval(poll);
  },[runs,submission]);

  const extensions=useMemo(()=>{const spaces=file.endsWith('.js')?2:4;return [file.endsWith('.py')?python():file.endsWith('.java')?java():file.endsWith('.js')?javascript():[],foldService.of((state,lineStart)=>importRangeAt(state,file,lineStart)),foldingFor(file),foldGutter(),keymap.of([indentWithTab]),indentUnit.of(' '.repeat(spaces)),EditorState.tabSize.of(spaces),EditorView.lineWrapping];},[file]);
  const matching=useMemo(()=>workspace?Object.keys(workspace.files).filter(path=>!search||`${path}\n${workspace.files[path]}`.toLowerCase().includes(search.toLowerCase())):[],[workspace,search]);
  const nodes=useMemo(()=>tree(matching),[matching]);
  const changed=workspace?Object.keys(workspace.files).filter(path=>workspace.files[path]!==workspace.original[path]):[];
  function render(nodes:TreeNode[],depth=0):ReactNode{return nodes.map(node=>node.children?<div key={node.path}><button className="repository-tree-node repository-folder" style={{paddingLeft:12+depth*15}} onClick={()=>setClosed(current=>{const next=new Set(current);if(next.has(node.path))next.delete(node.path);else next.add(node.path);return next;})}><span className="repository-tree-name"><span className="repository-tree-marker" aria-hidden="true">{closed.has(node.path)?'▸':'▾'}</span>{node.name}</span></button>{!closed.has(node.path)&&render(node.children,depth+1)}</div>:<button key={node.path} title={node.path} className={`repository-tree-node ${canEdit(node.path,workspace!)?'is-editable':'is-readonly'} ${file===node.path?'selected':''}`} style={{paddingLeft:20+depth*15}} onClick={()=>open(node.path)}><span className="repository-tree-name"><span className="repository-file-marker" aria-hidden="true">{canEdit(node.path,workspace!)?'●':'○'}</span>{node.name}{changed.includes(node.path)&&<span className="repository-dirty-mark">●</span>}</span><small>{canEdit(node.path,workspace!)?'Editable':'Read only'}</small></button>);}
  if(!workspace)return <section className="panel empty">{notice||'Preparing your isolated repository…'}</section>;
  const resizeStyle={'--repository-explorer-width':`${panelSizes.explorer}px`,'--repository-assistant-width':`${panelSizes.assistant}px`,'--repository-output-height':`${panelSizes.output}px`} as CSSProperties;
  const handle=(kind:ResizeKind,label:string,orientation:'vertical'|'horizontal',value:number)=><button type="button" className={`repository-splitter repository-splitter-${kind} ${orientation} ${resizing===kind?'active':''}`} role="separator" aria-label={label} aria-orientation={orientation} aria-valuenow={Math.round(value)} onPointerDown={event=>beginResize(kind,event)} onKeyDown={event=>resizeByKeyboard(kind,event)} title={label}/>;
  const outputTabs=[['statement','Problem'],['build','Build'],['examples','Test examples'],['diff','Changes']] as const;
  const failedStep=({COMPILATION_ERROR:'compilation',WRONG_ANSWER:'framework tests',RUNTIME_ERROR:'application/test execution',TIME_LIMIT_EXCEEDED:'test execution',MEMORY_LIMIT_EXCEEDED:'test execution',OUTPUT_LIMIT_EXCEEDED:'test output',INFRA_FAILURE:'judge infrastructure'} as Record<string,string>)[runs[0]?.verdict||'']||'build';
  return <div className={`repository-workspace ${collapsed?'explorer-collapsed':''} ${hintsEnabled&&!hintsCollapsed?'hints-visible':''} ${contestId?'':'practice-repository'} ${resizing?'is-resizing':''} ${resizing==='output'?'is-resizing-output':''}`} style={resizeStyle}>
    <header className="repository-global-toolbar"><div className="repository-toolbar-nav"><button className="secondary" onClick={onBack}>← Frameworks</button><button className="secondary" aria-expanded={!collapsed} onClick={()=>setCollapsed(value=>!value)}>{collapsed?'Show files':'Hide files'}</button>{hintsEnabled&&<button className="secondary" aria-expanded={!hintsCollapsed} onClick={()=>setHintsCollapsed(value=>!value)}>{hintsCollapsed?'Show assistant':'Hide assistant'}</button>}</div><div className="repository-toolbar-save"><span role="status">{saveStatus}</span><button className="secondary" disabled={!active} onClick={()=>void flush(recoveryConflict)}>{recoveryConflict?'Apply recovered edits':'Save'}</button><button className="secondary" disabled={!active||!file||!canEdit(file,workspace)} onClick={()=>void resetFile()}>Reset file</button></div></header>
    {!collapsed&&<aside className="repository-explorer"><div className="repository-section-head"><strong>Files</strong><span>{workspace.repositoryName}</span></div><div className="repository-file-legend"><span className="editable-key">● Editable</span><span className="readonly-key">○ Read only</span></div><input aria-label="Search repository" placeholder="Search files or contents" value={search} onChange={e=>setSearch(e.target.value)}/><div className="repository-tree">{render(nodes)}</div></aside>}
    {!collapsed&&handle('explorer','Resize file explorer','vertical',panelSizes.explorer)}
    <section className="repository-main"><div className="repository-current-file"><span>{file||'No file open'}</span>{file&&!canEdit(file,workspace)&&<small>Read only</small>}</div>
      <div className="repository-tabs">{opened.map(path=><div key={path} className={`repository-file-tab ${canEdit(path,workspace)?'is-editable':'is-readonly'} ${file===path?'selected':''}`}><button className="repository-file-tab-name" onClick={()=>open(path)} title={path}>{path.split('/').pop()}{changed.includes(path)?' ●':''}</button><button className="repository-file-tab-close" aria-label={`Close ${path}`} title={`Close ${path}`} onClick={()=>closeFile(path)}>×</button></div>)}</div>
      <div className={`repository-editor ${file&&canEdit(file,workspace)?'is-editable':'is-readonly'}`}>{file?<CodeMirror key={file} value={workspace.files[file]||''} editable={active&&canEdit(file,workspace)} theme={editorTheme==='dark'?oneDark:'light'} extensions={extensions} height="100%" onCreateEditor={view=>{const range=firstImportRange(view.state,file);if(range)view.dispatch({effects:foldEffect.of(range)});}} onChange={value=>edit(file,value)} onUpdate={update=>{if(update.selectionSet){const range=update.state.selection.main;setSelectedCode(update.state.doc.sliceString(range.from,range.to).slice(0,2000));}}}/>:<div className="repository-no-file">Select a file from the explorer.</div>}</div>
      <div className="repository-toolbar"><nav className="repository-output-tabs" aria-label="Workspace details" role="tablist">{outputTabs.map(([tab,label])=><button key={tab} type="button" role="tab" aria-selected={expanded===tab} className={expanded===tab?'selected':''} onClick={()=>{setExpanded(tab);setOutputOpen(true);}}>{label}</button>)}</nav>{outputOpen&&<button type="button" className="secondary repository-output-hide" onClick={()=>setOutputOpen(false)} aria-label="Hide workspace details">Hide panel</button>}<div className="repository-run-actions"><button className="secondary" disabled={!active||busy} onClick={()=>void run()}>Build</button><button className="primary" disabled={!active||busy} onClick={()=>void submit()}>Submit</button></div>{busy&&<span className="repository-build-status" role="status">Build running…</span>}</div>
      {outputOpen&&handle('output','Resize build and problem panel','horizontal',panelSizes.output)}
      {outputOpen&&<div className="repository-output">
        {expanded==='statement'&&<div className="repository-statement"><Statement value={statement}/></div>}
        {expanded==='build'&&<div className="repository-test-results">
          {runs.length>0?<div className={`repository-build-result ${runs[0].state!=='FINISHED'?'waiting':runs[0].verdict==='ACCEPTED'?'good':'bad'}`}><div className="repository-build-heading"><span className="repository-result-icon" aria-hidden="true">{runs[0].state!=='FINISHED'?'…':runs[0].verdict==='ACCEPTED'?'✓':'!'}</span><div><strong>{runs[0].state!=='FINISHED'?'Build in progress':runs[0].verdict==='ACCEPTED'?'Build passed':`Build failed at ${failedStep}`}</strong><small>{runs[0].state!=='FINISHED'?'The build is running; its step-by-step output will appear below.':runs[0].verdict==='ACCEPTED'?'Compilation and framework checks completed successfully.':`Failure stage: ${failedStep}. Review the complete transcript and diagnostics below.`}</small></div></div>{runs[0].actual_output&&<div className="repository-build-log"><label>Build transcript</label><pre>{runs[0].actual_output}</pre></div>}{runs[0].error_output&&<div className="repository-build-log"><label>Diagnostics</label><pre>{runs[0].error_output}</pre></div>}{!runs[0].actual_output&&!runs[0].error_output&&runs[0].state!=='FINISHED'&&<p className="repository-build-waiting">Waiting for the judge to start…</p>}{!runs[0].actual_output&&!runs[0].error_output&&runs[0].state==='FINISHED'&&<p className="repository-build-waiting">The build finished without producing console output.</p>}</div>:<div className="repository-build-empty"><strong>Build your changes</strong><p>The build compiles the project and runs its read-only framework checks.</p><button className="secondary" disabled={!active||busy} onClick={()=>void run()}>Run build</button></div>}
          {submission&&<div className={`repository-build-result ${submission.state!=='FINISHED'?'waiting':submission.verdict==='ACCEPTED'?'good':'bad'}`}><strong>Submission · {submission.state!=='FINISHED'?'Judging':submission.verdict?.replaceAll('_',' ')}</strong></div>}
        </div>}
        {expanded==='examples'&&<div className="repository-test-results repository-examples">
          <div className="repository-examples-intro"><strong>Public examples</strong><span>{workspace.publicTests.length} {workspace.publicTests.length===1?'case':'cases'}</span><p>Use these sample inputs to understand the expected behavior. They are examples, not a record of the latest build.</p></div>
          {workspace.publicTests.length?workspace.publicTests.map((test,index)=><article className="repository-example" key={index}><header><strong>Example {String(index+1).padStart(2,'0')}</strong><span>Input and expected output</span></header><div className="repository-example-grid"><div><label>Input</label><pre>{test.input||'(empty input)'}</pre></div><div><label>Expected output</label><pre>{test.expected||'(empty output)'}</pre></div></div></article>):<p>No public examples are available for this question.</p>}
        </div>}
        {expanded==='diff'&&<div className="repository-test-results">{changed.length?changed.map(path=><div key={path} className="repository-test"><strong>{path}</strong><pre className="repository-diff removed">{(workspace.original[path]||'').split('\n').map(line=>`- ${line}`).join('\n')}</pre><pre className="repository-diff added">{workspace.files[path].split('\n').map(line=>`+ ${line}`).join('\n')}</pre></div>):<p>No changes yet.</p>}</div>}
      </div>}{notice&&<div className="workspace-notice" role="status">{notice}</div>}
    </section>
    {hintsEnabled&&!hintsCollapsed&&handle('assistant','Resize AI assistant panel','vertical',panelSizes.assistant)}
    <AiAssistant api={api} workspaceId={workspace.id} problemName={workspace.repositoryName} framework={framework} active={active} collapsed={hintsCollapsed} onAvailability={setHintsEnabled} openedFile={file} selectedCode={selectedCode} beforeSend={()=>flush()}/>
  </div>;
}
