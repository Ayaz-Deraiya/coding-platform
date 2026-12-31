import {useEffect,useRef,useState} from 'react';
import type {ReactNode,KeyboardEvent} from 'react';

type Api=(path:string,options?:RequestInit)=>Promise<any>;
type AiRequest={id:string;question:string;status:string;response_text:string;error_code?:string;queue_position?:number;estimated_wait_seconds?:number};
type History={enabled:boolean;allowance:number;used:number;remaining:number;resetInSeconds:number;assessmentRemaining?:number;hasPending:boolean;requests:AiRequest[]};

function inlineResponse(text:string):ReactNode[]{
  return text.split(/(\*\*[^*]+\*\*|`[^`]+`)/g).map((part,index)=>{
    if(part.startsWith('**')&&part.endsWith('**'))return <strong key={index}>{part.slice(2,-2)}</strong>;
    if(part.startsWith('`')&&part.endsWith('`'))return <code key={index}>{part.slice(1,-1)}</code>;
    return part;
  });
}

function AssistantResponse({text}:{text:string}){
  const blocks=text.trim().split(/(^```[^\r\n]*\r?\n[\s\S]*?^```[ \t]*$)/gm)
    .flatMap(part=>part.startsWith('```')?[part]:part.split(/\n\s*\n/)).map(part=>part.trim()).filter(Boolean);
  return <div className="ai-response">{blocks.map((block,index)=>{
    const fenced=block.match(/^```[A-Za-z0-9_-]*\r?\n([\s\S]*?)\r?\n```$/);
    if(fenced)return <pre className="ai-code-block" key={index}><code>{fenced[1]}</code></pre>;
    const lines=block.split(/\r?\n/);
    if(lines.every(line=>/^\s*[-*]\s+/.test(line)))return <ul key={index}>{lines.map((line,lineIndex)=><li key={lineIndex}>{inlineResponse(line.replace(/^\s*[-*]\s+/,''))}</li>)}</ul>;
    if(lines.every(line=>/^\s*\d+[.)]\s+/.test(line)))return <ol key={index}>{lines.map((line,lineIndex)=><li key={lineIndex}>{inlineResponse(line.replace(/^\s*\d+[.)]\s+/,''))}</li>)}</ol>;
    const heading=lines[0].match(/^#{1,3}\s+(.+)$/);
    if(heading)return <section key={index}><h4>{inlineResponse(heading[1])}</h4>{lines.slice(1).length>0&&<p>{inlineResponse(lines.slice(1).join(' '))}</p>}</section>;
    return <p key={index}>{inlineResponse(block.replace(/\r?\n/g,' '))}</p>;
  })}</div>;
}

function assistantError(code?:string){
  if(code==='INCOMPLETE_ANSWER'||code==='EMPTY_RESPONSE')return 'The assistant could not produce a complete answer. Please try again.';
  if(code==='RATE_LIMITED')return 'The AI provider is temporarily busy.';
  return code?.replaceAll('_',' ').toLowerCase();
}

export default function AiAssistant({api,workspaceId,problemName,framework,active,collapsed,onAvailability,openedFile,selectedCode,beforeSend}:{api:Api;workspaceId:string;problemName:string;framework:string;active:boolean;collapsed:boolean;onAvailability:(enabled:boolean)=>void;openedFile:string;selectedCode:string;beforeSend:()=>Promise<boolean>}){
  const [info,setInfo]=useState<History|null>(null);
  const [request,setRequest]=useState<AiRequest|null>(null);
  const [question,setQuestion]=useState('');
  const [notice,setNotice]=useState('');
  const [sending,setSending]=useState(false);
  const [resetAt,setResetAt]=useState(0);
  const [now,setNow]=useState(Date.now());
  const retry=useRef<{key:string;question:string;file:string;selection:string}|null>(null);
  const conversation=useRef<HTMLDivElement>(null);
  const pending=!!request&&['QUEUED','ACTIVE'].includes(request.status);
  const countdown=Math.max(0,Math.ceil((resetAt-now)/1000));
  const timerText=`${Math.floor(countdown/60)}:${String(countdown%60).padStart(2,'0')}`;

  async function reload(){
    const result:History=await api(`/ai/workspaces/${workspaceId}`);
    setInfo(result);onAvailability(result.enabled);
    setResetAt(Date.now()+result.resetInSeconds*1000);setNow(Date.now());
    return result;
  }
  useEffect(()=>{
    void reload().then(result=>{const running=result.requests.find(item=>['QUEUED','ACTIVE'].includes(item.status));if(running)void api(`/ai/requests/${running.id}`).then(setRequest);}).catch(error=>setNotice(String(error)));
  },[workspaceId]);
  useEffect(()=>{
    const tick=window.setInterval(()=>setNow(Date.now()),1000);
    const refresh=window.setInterval(()=>{void reload().catch(()=>{});},15000);
    return()=>{clearInterval(tick);clearInterval(refresh);};
  },[workspaceId]);
  useEffect(()=>{
    if(info?.used&&resetAt>0&&countdown===0)void reload().catch(()=>{});
  },[countdown,resetAt,info?.used]);
  useEffect(()=>{
    if(!request||!pending)return;
    const poll=window.setInterval(()=>{void api(`/ai/requests/${request.id}`).then((value:AiRequest)=>{setRequest(value);if(!['ACTIVE','QUEUED'].includes(value.status))void reload();}).catch(error=>setNotice(String(error)));},1500);
    return()=>clearInterval(poll);
  },[request?.id,pending]);

  useEffect(()=>{const panel=conversation.current;if(panel)panel.scrollTop=panel.scrollHeight;},[request?.id,request?.status,info?.requests.length,collapsed]);

  async function send(){
    if(!question.trim()||!active||pending||info?.hasPending||sending||!info?.remaining||info.assessmentRemaining===0)return;
    setSending(true);setNotice('');
    const text=question.trim();
    if(!retry.current||retry.current.question!==text||retry.current.file!==openedFile||retry.current.selection!==selectedCode)retry.current={key:crypto.randomUUID(),question:text,file:openedFile,selection:selectedCode};
    const current=retry.current;
    try {
      if(!await beforeSend()){setNotice('Save your changes before asking about the code.');return;}
      setRequest(await api('/ai/requests',{method:'POST',headers:{'Idempotency-Key':current.key},body:JSON.stringify({workspaceId,question:current.question,openedFile:current.file||undefined,selectedCode:current.selection||undefined})}));
      retry.current=null;setQuestion('');await reload();
    }catch(error){setNotice(String(error));void reload().catch(()=>{});}finally{setSending(false);}
  }
  async function cancel(){if(!request)return;try{setRequest(await api(`/ai/requests/${request.id}`,{method:'DELETE'}));await reload();}catch(error){setNotice(String(error));}}
  if(!info?.enabled)return null;
  return <aside className={`repository-ai ${collapsed?'collapsed':''}`} aria-label="AI assistant">
    <div className="ai-assistant-head"><div><strong>AI assistant</strong></div><div className="ai-context"><span title={problemName}>{problemName}</span><span className="ai-context-framework">{framework.replaceAll('_',' ')}</span></div></div>
    <div className="ai-usage"><strong>{info.remaining} / {info.allowance} requests available</strong>
      {info.used>0&&<span className="ai-countdown" role="timer">Next request in {timerText}</span>}
      {info.assessmentRemaining!==undefined&&<small>{info.assessmentRemaining} requests remaining in this assessment</small>}
    </div>
    <div className="ai-conversation" ref={conversation}>{info.requests.filter(item=>item.id!==request?.id).slice(0,6).reverse().map(item=><article className="ai-message" key={item.id}><div className="ai-message-question"><small>You</small><strong>{item.question}</strong></div><div className="ai-message-answer"><small>AI assistant</small>{item.response_text?<AssistantResponse text={item.response_text}/>:<p>{item.status}</p>}</div></article>)}
      {request&&<article className="ai-message"><div className="ai-message-question"><small>You</small><strong>{request.question}</strong></div><div className="ai-message-answer"><small>AI assistant</small>{pending?<span className="ai-status" role="status"><span className="ai-thinking" aria-hidden="true"><i/><i/><i/></span>{request.status==='QUEUED'?`${request.error_code==='INCOMPLETE_ANSWER'?'Retrying incomplete answer':'In queue'} · about ${request.estimated_wait_seconds||0}s`:'Preparing answer'}</span>:<>{request.response_text&&<AssistantResponse text={request.response_text} />}{request.error_code&&<p className="ai-error">{assistantError(request.error_code)}</p>}</>}</div>{request.status==='QUEUED'&&<button className="secondary ai-cancel" onClick={()=>void cancel()}>Cancel request</button>}</article>}
      {!request&&!info.requests.length&&<><p className="ai-empty">Ask a programming question or get a targeted hint about this repository.</p><div className="ai-suggestions"><button type="button" onClick={()=>setQuestion('Explain the key requirements in this problem without giving me the solution.')}>Explain the requirements</button><button type="button" onClick={()=>setQuestion('Help me reason about the reported behavior. Give me a hint, not a fix.')}>Help me reason about a behavior</button></div></>}
    </div>
    <form className="ai-compose" onSubmit={event=>{event.preventDefault();void send();}}><textarea aria-label="Message the AI assistant" value={question} onChange={e=>setQuestion(e.target.value)} onKeyDown={(event:KeyboardEvent<HTMLTextAreaElement>)=>{if(event.key==='Enter'&&(event.ctrlKey||event.metaKey)){event.preventDefault();void send();}}} placeholder="Ask a programming question…" maxLength={2000} rows={3}/><div className="ai-compose-footer"><small><kbd>Ctrl</kbd> + <kbd>Enter</kbd></small><button className="primary ai-send" type="submit" aria-label="Send message (Ctrl+Enter)" title="Send message · Ctrl+Enter" disabled={!active||pending||info.hasPending||sending||!question.trim()||info.remaining===0||info.assessmentRemaining===0}>{sending?<span className="ai-send-spinner" aria-hidden="true"/>:<span aria-hidden="true" className="ai-send-icon">↑</span>}<span>{sending?'Sending…':'Send'}</span></button></div></form>
    {notice&&<div className="workspace-notice" role="status">{notice}</div>}
  </aside>;
}
