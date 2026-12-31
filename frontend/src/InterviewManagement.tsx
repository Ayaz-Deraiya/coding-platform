import { useCallback, useEffect, useRef, useState } from 'react';

type Api = <T=any>(path:string,options?:RequestInit)=>Promise<T>;
type Interview = {
  id:string;
  candidate_name:string;
  candidate_email:string;
  role_title:string;
  status:string;
  created_at:string;
  expires_at:string;
  session_id:string|null;
  session_status:string|null;
  answer_count:number;
  email_status:string|null;
  assessment_status:string;
};
type Turn = {id:string;speaker:'INTERVIEWER'|'CANDIDATE';content:string;created_at:string;turn_type?:string};
type Review = {
  source?:string;excerpts?:{question:string;answer:string}[];
  summary:string;
  strengths:{competency:string;evidence:string}[];
  areas_to_probe:{competency:string;reason:string}[];
  follow_up_questions:string[];
  human_review_required:boolean;
};
type MonitoringEvent = {event_type:string;started_at:string;ended_at:string;confidence:number|null;image_quality:number|null};
type InterviewDetail = Interview & {
  turns:Turn[];monitoring_events:MonitoringEvent[];assessment_json:string|null;assessment_error:string|null;
};

const fieldError=(reason:unknown)=>reason instanceof Error?reason.message:String(reason);
const emailStatusLabel=(status:string|null)=>status==='SENT'?'SMTP accepted (delivery unconfirmed)':status||'Email queued';
const monitoringLabel=(type:string)=>({
  TAB_HIDDEN:'Interview page was hidden',
  FULLSCREEN_EXIT:'Full-screen mode was exited',
  CAMERA_INTERRUPTED:'Camera access was interrupted',
  MICROPHONE_INTERRUPTED:'Microphone access was interrupted',
  LOW_LIGHT:'Low-light camera conditions',
  FACE_ABSENCE:'Face was not clearly visible',
  MULTIPLE_FACES:'Multiple faces were visible',
  POSSIBLE_HEAD_TURN:'Possible head turn (low-confidence estimate)',
  SPEECH_RECOGNITION_INTERRUPTED:'On-device speech recognition was interrupted'
}[type]||'Other interview monitoring event');

export default function InterviewManagement({api,createEnabled=true}:{api:Api;createEnabled?:boolean}) {
  const apiRef=useRef(api);
  apiRef.current=api;
  const stableApi=useCallback<Api>((path,options)=>apiRef.current(path,options),[]);
  const [items,setItems]=useState<Interview[]>([]);
  const [selected,setSelected]=useState<InterviewDetail|null>(null);
  const [query,setQuery]=useState('');
  const [candidateName,setCandidateName]=useState('');
  const [candidateEmail,setCandidateEmail]=useState('');
  const [roleTitle,setRoleTitle]=useState('');
  const [jobDescription,setJobDescription]=useState('');
  const [experienceLevel,setExperienceLevel]=useState('MID');
  const [resumeFile,setResumeFile]=useState<File|null>(null);
  const [resumeName,setResumeName]=useState('');
  const [resumeStatus,setResumeStatus]=useState('');
  const [resumeBusy,setResumeBusy]=useState(false);
  const [expiresInDays,setExpiresInDays]=useState(7);
  const [busy,setBusy]=useState(false);
  const [error,setError]=useState('');
  const [notice,setNotice]=useState('');

  const load=useCallback(async()=>{
    const result=await stableApi('/interview-management') as Interview[];
    setItems(result);
  },[stableApi]);

  const detailRequest=useRef<AbortController|null>(null);
  const open=useCallback(async(id:string,background=false)=>{
    if(background&&(document.hidden||detailRequest.current))return;
    detailRequest.current?.abort();
    const controller=new AbortController();
    detailRequest.current=controller;
    if(!background)setError('');
    try {
      const detail=await stableApi('/interview-management/'+id,{signal:controller.signal}) as InterviewDetail;
      if(!controller.signal.aborted)setSelected(detail);
    } catch(reason) {
      if(!controller.signal.aborted)setError(fieldError(reason));
    } finally {
      if(detailRequest.current===controller)detailRequest.current=null;
    }
  },[stableApi]);

  function closeDetail() {
    detailRequest.current?.abort();
    detailRequest.current=null;
    setSelected(null);
  }

  useEffect(()=>{
    void load().catch(reason=>setError(fieldError(reason)));
    return ()=>detailRequest.current?.abort();
  },[load]);
  useEffect(()=>{
    if(!selected||!['PENDING','GENERATING'].includes(selected.assessment_status))return;
    const refresh=()=>void open(selected.id,true);
    const timer=window.setInterval(refresh,4000);
    document.addEventListener('visibilitychange',refresh);
    return ()=>{
      window.clearInterval(timer);
      document.removeEventListener('visibilitychange',refresh);
    };
  },[selected?.id,selected?.assessment_status,open]);

  async function createInterview(event:React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true);setError('');setNotice('');
    try {
      const details={candidateName,candidateEmail,roleTitle,jobDescription,experienceLevel,durationSeconds:7200,expiresInDays};
      const form=new FormData();
      form.append('details',new Blob([JSON.stringify(details)],{type:'application/json'}));
      if(!resumeFile)throw new Error('Choose a PDF resume before sending the invitation.');
      form.append('resume',resumeFile);
      await stableApi('/interview-management',{method:'POST',body:form});
      setCandidateName('');setCandidateEmail('');setRoleTitle('');setJobDescription('');setResumeFile(null);setResumeName('');setResumeStatus('');
      setNotice(`Invitation queued for ${candidateEmail}.`);
      await load();
    } catch(reason){setError(fieldError(reason));}
    finally{setBusy(false);}
  }

  async function readResumePdf(event:React.ChangeEvent<HTMLInputElement>) {
    const file=event.target.files?.[0];
    event.target.value='';
    if(!file)return;
    setError('');setResumeStatus('');setResumeBusy(true);
    try {
      if(!file.name.toLowerCase().endsWith('.pdf')||file.size===0||file.size>10*1024*1024) {
        throw new Error('Choose a non-empty PDF file no larger than 10 MB.');
      }
      const header=await file.slice(0,5).text();
      if(header!=='%PDF-')throw new Error('The selected file is not a valid PDF.');
      if(file.type&&file.type!=='application/pdf'&&file.type!=='application/octet-stream') {
        throw new Error('Choose a PDF file. Other file formats are not accepted.');
      }
      setResumeFile(file);setResumeName(file.name);
      setResumeStatus(`${file.name} selected. The server will validate it and extract text; the original PDF is not retained.`);
    } catch(reason) {
      setResumeFile(null);setResumeName('');
      setError(fieldError(reason));
    } finally {setResumeBusy(false);}
  }

  async function prepareReview(id:string) {
    setBusy(true);setError('');
    try {await stableApi(`/interview-management/${id}/evaluate`,{method:'POST'});await open(id);setNotice('Preparing a human-reviewed interview summary.');}
    catch(reason){setError(fieldError(reason));}
    finally{setBusy(false);}
  }

  async function resendInvitation(item:Interview) {
    setBusy(true);setError('');setNotice('');
    try {
      await stableApi(`/interview-management/${item.id}/resend`,{method:'POST'});
      setNotice(`A fresh private link is queued for ${item.candidate_email}. The previous link has been invalidated.`);
      await load();
    } catch(reason){setError(fieldError(reason));}
    finally{setBusy(false);}
  }

  async function deleteInterview(item:Interview) {
    if(!window.confirm(`Permanently delete ${item.candidate_name}'s resume, interview transcript, and review? This cannot be undone.`))return;
    setBusy(true);setError('');
    try {
      await stableApi(`/interview-management/${item.id}`,{method:'DELETE'});
      if(selected?.id===item.id)closeDetail();
      await load();setNotice('Interview data permanently deleted.');
    } catch(reason){setError(fieldError(reason));}
    finally{setBusy(false);}
  }

  function parseReview(value:string|null):Review|null {
    if(!value)return null;
    try{return JSON.parse(value) as Review;}
    catch{return null;}
  }
  const filtered=items.filter(item=>`${item.candidate_name} ${item.candidate_email} ${item.role_title} ${item.status}`.toLowerCase().includes(query.trim().toLowerCase()));
  const generating=selected?.assessment_status==='PENDING'||selected?.assessment_status==='GENERATING';
  const review=generating?null:parseReview(selected?.assessment_json||null);
  const answerCount=selected?.turns.filter(turn=>turn.speaker==='CANDIDATE'&&turn.turn_type!=='CLARIFICATION').length||0;

  return <div className="interview-management">
    {error&&<div className="message" role="alert">{error}</div>}
    {notice&&<div className="message voice-notice" role="status">{notice}</div>}
    {!selected?<div className="interview-management-grid">
      <section className="panel interview-create-card">
        <span className="admin-kicker">NEW INTERVIEW</span>
        <h2>Invite a candidate</h2>
        <p>Enter the candidate’s resume and role details. The candidate receives a private link and can start within the invitation window.</p>
        {!createEnabled&&<div className="workspace-subscription-notice" role="status"><div><strong>Workspace subscription required</strong><p>Viewing existing interviews is available; an active workspace subscription is required to send new invitations.</p></div><a href="/pricing">View plans</a></div>}
        <form onSubmit={event=>void createInterview(event)}>
          <div className="interview-form-row">
            <label>Candidate name<input required maxLength={160} value={candidateName} onChange={event=>setCandidateName(event.target.value)} placeholder="e.g. Asha Patel"/></label>
            <label>Candidate email<input required type="email" maxLength={320} value={candidateEmail} onChange={event=>setCandidateEmail(event.target.value)} placeholder="candidate@example.com"/></label>
          </div>
          <label>Role title<input required maxLength={200} value={roleTitle} onChange={event=>setRoleTitle(event.target.value)} placeholder="e.g. Backend Engineer"/></label>
          <label>Role description and skills<textarea required maxLength={6000} rows={4} value={jobDescription} onChange={event=>setJobDescription(event.target.value)} placeholder="Describe the role, required skills, and the areas to explore."/></label>
          <label>Candidate experience level<select value={experienceLevel} onChange={event=>setExperienceLevel(event.target.value)}><option value="FRESHER">Fresher / entry level</option><option value="JUNIOR">Junior</option><option value="MID">Mid level</option><option value="SENIOR">Senior</option><option value="LEAD">Lead / principal</option></select></label>
          <label>Candidate resume (PDF)<input type="file" accept=".pdf,application/pdf" onChange={event=>void readResumePdf(event)} aria-describedby="resume-upload-help"/></label>
          <small id="resume-upload-help" className="interview-privacy-note">PDF only · up to 10 MB and 30 pages · selectable text required. The original PDF is not retained.</small>
          {resumeName&&<p className="interview-resume-status" role="status">{resumeStatus}</p>}
          {resumeBusy&&<p className="interview-resume-status" role="status">Checking PDF…</p>}
          <div className="interview-form-row">
            <label>Invitation expires in<select value={expiresInDays} onChange={event=>setExpiresInDays(Number(event.target.value))}><option value={1}>1 day</option><option value={3}>3 days</option><option value={7}>7 days</option><option value={14}>14 days</option><option value={30}>30 days</option></select></label>
          </div>
          <button className="primary" disabled={busy||resumeBusy||!resumeFile||!createEnabled}>{busy?'Sending invitation…':'Send interview invitation'}</button>
        </form>
      </section>
      <section className="panel interview-list-card">
        <div className="panel-head"><span>Sent interviews</span><span>{items.length} total</span></div>
        <label>Find a candidate<input type="search" value={query} onChange={event=>setQuery(event.target.value)} placeholder="Name, email, role, or status"/></label>
        <div className="interview-list">{filtered.map(item=><article className="interview-list-item" key={item.id}>
          <div><strong>{item.candidate_name}</strong><span>{item.role_title}</span><small>{item.candidate_email}</small></div>
          <div className="interview-list-status"><span>{item.status}</span><small>{emailStatusLabel(item.email_status)} · {item.answer_count||0} answers</small></div>
          <div className="interview-list-actions"><button className="secondary" onClick={()=>void open(item.id)}>Review</button>{item.status==='PENDING'&&<button className="secondary" disabled={busy} onClick={()=>void resendInvitation(item)}>Resend</button>}</div>
        </article>)}
        {!filtered.length&&<p className="empty">{items.length?'No interviews match your search.':'No interviews yet. Create an invitation to get started.'}</p>}</div>
      </section>
    </div>:<section className="panel interview-review-card">
      <div className="voice-session-heading"><div><span className="admin-kicker">CANDIDATE REVIEW</span><h2>{selected.candidate_name} · {selected.role_title}</h2><p>{selected.candidate_email}</p></div><span className="voice-state ready">{selected.status}</span></div>
      <button className="secondary" onClick={closeDetail}>← All interviews</button>
      <p className="interview-review-meta">{answerCount} candidate answers · Invitation expires {new Date(selected.expires_at).toLocaleString()}</p>
      {selected.session_id&&<section className="interview-review-transcript"><h3>Interview transcript</h3>{selected.turns.map(turn=><article className={`voice-turn ${turn.speaker.toLowerCase()}`} key={turn.id}><div><strong>{turn.speaker==='INTERVIEWER'?'Interviewer':'Candidate'}</strong><time>{new Date(turn.created_at).toLocaleString()}</time></div><p>{turn.content}</p></article>)}</section>}
      {selected.monitoring_events?.length>0&&<section className="interview-monitoring-review"><h3>Session monitoring · human review only</h3><p>Observational metadata only; signals may be inaccurate and are not an automated score or hiring decision. No photos, video, or audio are stored. Events expire after 30 days.</p><ul>{selected.monitoring_events.map((event,index)=><li key={`${event.event_type}-${event.started_at}-${index}`}><time>{new Date(event.started_at).toLocaleString()}</time><span>{monitoringLabel(event.event_type)}</span>{event.confidence!==null&&<small>Signal confidence: {Math.round(event.confidence*100)}%</small>}</li>)}</ul></section>}
      {review?<section className="interview-ai-review"><span className="admin-kicker">INTERVIEW REVIEW · HUMAN REVIEW REQUIRED</span><h3>Interview summary</h3><p>{review.summary}</p>{review.excerpts?.map((item,index)=><article key={index}><strong>{item.question}</strong><p>{item.answer}</p></article>)}{review.strengths.length>0&&<h4>Evidence observed</h4>}{review.strengths.map((item,index)=><article key={`s${index}`}><strong>{item.competency}</strong><p>{item.evidence}</p></article>)}{review.areas_to_probe.length>0&&<h4>Areas to verify</h4>}{review.areas_to_probe.map((item,index)=><article key={`a${index}`}><strong>{item.competency}</strong><p>{item.reason}</p></article>)}{review.follow_up_questions.length>0&&<><h4>Suggested follow-up questions</h4><ul>{review.follow_up_questions.map((item,index)=><li key={index}>{item}</li>)}</ul></>}{review.source==='transcript'&&<button className="secondary" disabled={busy} onClick={()=>void prepareReview(selected.id)}>Generate AI summary</button>}</section>
        :selected.assessment_status==='FAILED'?<section className="interview-ai-review"><h3>Transcript notes</h3>
          <p>{answerCount} responses saved. Review the transcript above or generate a new summary.</p>
          <button className="secondary" disabled={busy} onClick={()=>void prepareReview(selected.id)}>Retry review</button>
        </section>
        :selected.assessment_status==='PENDING'||selected.assessment_status==='GENERATING'?<div className="message voice-notice" role="status">Preparing the evidence-based review…</div>
        :selected.session_status==='COMPLETED'&&answerCount===0?<p>No candidate answers were submitted, so there is no review to prepare.</p>
        :selected.session_status==='COMPLETED'?<button className="primary" disabled={busy} onClick={()=>void prepareReview(selected.id)}>Prepare interview review</button>
        :<p>The candidate interview report will appear here after they finish.</p>}
      <div className="interview-review-actions"><button className="secondary danger" disabled={busy} onClick={()=>void deleteInterview(selected)}>Delete resume and interview data</button></div>
    </section>}
  </div>;
}
