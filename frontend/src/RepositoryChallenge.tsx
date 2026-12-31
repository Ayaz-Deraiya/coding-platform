import {useEffect, useState} from 'react';
import RepositoryWorkspace from './RepositoryWorkspace';
import {Statement} from './SolveWorkspace';

const frameworks:Record<string,{name:string;language:string}>={
  FASTAPI:{name:'FastAPI',language:'Python'},
  SPRING_BOOT:{name:'Spring Boot',language:'Java'},
  EXPRESS:{name:'Express',language:'JavaScript'},
  PYTHON_STDIN:{name:'Python',language:'Python 3'},
};

export default function RepositoryChallenge({contestId,problemId,statement,api,active,signedIn,onSignIn,onBack}:{contestId:string|null;problemId:string;statement:string;api:(path:string,options?:RequestInit)=>Promise<any>;active:boolean;signedIn:boolean;onSignIn:()=>void;onBack:()=>void}){
  const [options,setOptions]=useState<string[]>([]);
  const [selected,setSelected]=useState<string|null>(null);
  const [choice,setChoice]=useState('');
  const [error,setError]=useState('');
  useEffect(()=>{
    let disposed=false;
    const query=new URLSearchParams({problemId});
    if(contestId)query.set('contestId',contestId);
    api(`/workspaces/frameworks?${query}`).then((items:string[])=>{if(!disposed){setOptions(items);setChoice(items[0]||'');}}).catch((reason:unknown)=>{if(!disposed)setError(String(reason));});
    return()=>{disposed=true;};
  },[contestId,problemId]);
  if(selected&&signedIn)return <RepositoryWorkspace key={selected} contestId={contestId} problemId={problemId} framework={selected} statement={statement} api={api} active={active} onBack={()=>setSelected(null)}/>;
  const heading=statement.match(/^##\s+([^\r\n]+)\r?\n/);
  return <section className="panel repository-preview framework-picker">
    <button className="secondary" onClick={onBack}>← {contestId?'Assessment':'Problems'}</button>
    <h1>{heading?.[1]||'Code debugging'}</h1>
    <div className="debugging-reference"><a className="secondary" href="/debugging-reference-spring-boot.zip" download>Download Spring Boot sample project (.zip)</a><p>Includes the task brief, starter project, acceptance tests and a worked solution. It is an example, not your live assessment project.</p></div>
    <div className="framework-select"><fieldset><legend>Framework</legend><div className="framework-options">{options.map(option=>{const item=frameworks[option];return item&&<label key={option} className={`framework-choice ${choice===option?'selected':''}`}><input type="radio" name="repository-framework" value={option} checked={choice===option} onChange={()=>setChoice(option)}/><span><strong>{item.name}</strong><small>{item.language}</small></span></label>;})}</div></fieldset><button className="primary" disabled={!choice||!active} onClick={()=>signedIn?setSelected(choice):onSignIn()}>{signedIn?'Open workspace':'Sign in to start'}</button></div>
    {error?<p role="alert">{error}</p>:!options.length&&<p>Loading frameworks…</p>}
    <Statement value={heading?statement.slice(heading[0].length):statement}/>
  </section>;
}
