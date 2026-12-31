import { useEffect, useState } from 'react';
import { defaultProctoring, parsePolicy, type ProctoringPolicy } from './proctoringPolicy';
import ContestAnalytics from './ContestAnalytics';

type Api = (path:string, options?:RequestInit)=>Promise<any>;
type Question = {id:string;slug:string;question_type:'CODING'|'MCQ'|'REPOSITORY';status?:string;visibility?:string;positive_marks?:number;negative_marks?:number;partial_scoring?:boolean;ai_enabled?:boolean};
type Selection = {problemId:string;points:number;negativePoints?:number;partialScoring?:boolean;isOptional?:boolean};
type QuestionFilter='ALL'|'CODING'|'MCQ'|'AI_ASSISTED'|'REPOSITORY';
type Contest = {id:string;slug:string;title:string;status:string;starts_at:string;ends_at:string;question_count:number;invited_count:number};
type Invitation = {id:string;email:string;user_id:string|null;accepted_at:string|null;delivery_status?:string|null};
type ImportRow = {row:number;email:string;name:string;status:string;registered?:boolean;message?:string;invitationToken?:string};
type ImportResult = {rows:ImportRow[];successful:number;failed:number};
type Form = {slug:string;title:string;description:string;instructions:string;startsAt:string;endsAt:string;attemptDurationSeconds:number;maxParticipants:number;randomizeQuestions:boolean;randomizeOptions:boolean};
const empty:Form = {slug:'',title:'',description:'',instructions:'',startsAt:'',endsAt:'',attemptDurationSeconds:3600,maxParticipants:20,randomizeQuestions:false,randomizeOptions:false};
const localDate = (value:string) => {const date=new Date(value);return new Date(date.getTime()-date.getTimezoneOffset()*60000).toISOString().slice(0,16);};
const questionLabel=(question:Question)=>question.question_type==='REPOSITORY'?(question.ai_enabled?'AI-assisted debugging':'Code debugging · AI off'):question.question_type==='MCQ'?'Multiple choice':'Coding';

export default function PrivateContestManager({api,maker,canManage=true}:{api:Api;maker:boolean;canManage?:boolean}) {
  const [contests,setContests]=useState<Contest[]>([]);
  const [analyticsContest,setAnalyticsContest]=useState<string|null>(null);
  const [draftId,setDraftId]=useState('');
  const [step,setStep]=useState(0);
  const [form,setForm]=useState<Form>(empty);
  const [proctoring,setProctoring]=useState<ProctoringPolicy>({...defaultProctoring});
  const [questions,setQuestions]=useState<Question[]>([]);
  const [questionFilter,setQuestionFilter]=useState<QuestionFilter>('ALL');
  const [questionSearch,setQuestionSearch]=useState('');
  const [selected,setSelected]=useState<Selection[]>([]);
  const [invitations,setInvitations]=useState<Invitation[]>([]);
  const [email,setEmail]=useState('');
  const [userId,setUserId]=useState('');
  const [name,setName]=useState('');
  const [csv,setCsv]=useState('');
  const [preview,setPreview]=useState<ImportResult|null>(null);
  const [delivery,setDelivery]=useState<ImportRow[]>([]);
  const [busy,setBusy]=useState(false);
  const [notice,setNotice]=useState('');

  useEffect(()=>{const target=new URLSearchParams(location.search).get('analytics');if(target)setAnalyticsContest(target);},[]);
  async function reload() {setContests(await api('/assessment-contests'))}
  async function loadQuestions() {
    const publicQuestions:Question[]=await api('/problems');
    let own:Question[]=[];
    if(maker) {
      for(let offset=0;;offset+=100) {
        const page:Question[]=await api(`/question-bank?offset=${offset}&limit=100`);
        own.push(...page.filter(question=>question.status==='PUBLISHED'));
        if(page.length<100)break;
      }
    }
    setQuestions([...publicQuestions.map(q=>({...q,visibility:'PUBLIC'})),...own]);
  }
  useEffect(()=>{void Promise.all([reload(),loadQuestions()]).catch(error=>setNotice(String(error)));},[]);
  async function perform(work:()=>Promise<void>) {
    setBusy(true);setNotice('');try{await work();}catch(error){setNotice(String(error));}finally{setBusy(false);}
  }
  function update<K extends keyof Form>(key:K,value:Form[K]) {setForm(current=>({...current,[key]:value}));}
  function newDraft() {setForm(empty);setProctoring({...defaultProctoring});setSelected([]);setDraftId('');setInvitations([]);setDelivery([]);setPreview(null);setStep(1);}
  async function openDraft(id:string) {
    const contest=await api(`/assessment-contests/${id}`);
    setDraftId(id);setForm({slug:contest.slug,title:contest.title,description:contest.description,instructions:contest.instructions,startsAt:localDate(contest.starts_at),endsAt:localDate(contest.ends_at),attemptDurationSeconds:contest.attempt_duration_seconds,maxParticipants:contest.max_participants,randomizeQuestions:contest.randomize_questions,randomizeOptions:contest.randomize_options});
    setSelected(contest.questions.map((question:any)=>({problemId:question.problem_id,points:question.points,negativePoints:question.negative_points,partialScoring:question.partial_scoring,isOptional:question.is_optional})));
    setProctoring(parsePolicy(contest.proctoring_policy));
    setInvitations(await api(`/assessment-contests/${id}/invitations`));setStep(1);setPreview(null);setDelivery([]);
  }
  function validateBasic() {
    if(!form.title.trim()||!form.slug.trim()||!form.startsAt||!form.endsAt||new Date(form.endsAt).getTime()<=new Date(form.startsAt).getTime()) throw new Error('Enter a title, slug and valid assessment window.');
    if(form.attemptDurationSeconds<60||form.attemptDurationSeconds*1000>new Date(form.endsAt).getTime()-new Date(form.startsAt).getTime()) throw new Error('Attempt duration must fit within the assessment window.');
  }
  async function saveDraft() {
    validateBasic();
    const data=await api(draftId?`/assessment-contests/${draftId}`:'/assessment-contests',{method:draftId?'PUT':'POST',body:JSON.stringify({...form,startsAt:new Date(form.startsAt).toISOString(),endsAt:new Date(form.endsAt).toISOString(),questions:selected,proctoring})});
    setDraftId(data.id);await reload();setNotice('Draft saved.');return data.id as string;
  }
  function invitationBody() {return csv?{csv}:{recipients:[{email,userId,name}]};}
  async function importPreview() {setPreview(await api(`/assessment-contests/${draftId}/invitations/preview`,{method:'POST',body:JSON.stringify(invitationBody())}));}
  async function importInvitations() {
    const response:ImportResult=await api(`/assessment-contests/${draftId}/invitations`,{method:'POST',body:JSON.stringify(invitationBody())});
    setPreview(response);setDelivery(current=>[...current,...response.rows.filter(row=>!!row.invitationToken)]);setInvitations(await api(`/assessment-contests/${draftId}/invitations`));await reload();
    setNotice(`${response.successful} invitations added. ${response.failed} rows skipped.`);
  }
  async function publish() {await api(`/assessment-contests/${draftId}/publish`,{method:'POST'});setStep(0);await reload();setNotice('Private contest scheduled.');}

  const visibleQuestions=questions.filter(question=>{
    const matchesType=questionFilter==='ALL'
      ||questionFilter==='CODING'&&question.question_type==='CODING'
      ||questionFilter==='MCQ'&&question.question_type==='MCQ'
      ||questionFilter==='AI_ASSISTED'&&question.question_type==='REPOSITORY'&&question.ai_enabled
      ||questionFilter==='REPOSITORY'&&question.question_type==='REPOSITORY'&&!question.ai_enabled;
    return matchesType&&question.slug.toLowerCase().includes(questionSearch.trim().toLowerCase());
  });
  if(analyticsContest)return <ContestAnalytics api={api} contestId={analyticsContest} onBack={()=>setAnalyticsContest(null)}/>;
  return <div className="admin-portal">
    {notice&&<div className="message" role="status">{notice}</div>}
    {!canManage&&<section className="workspace-subscription-notice" role="status"><div><strong>Read-only workspace</strong><p>Existing contests and results remain available. An active subscription is required to create or change assessments.</p></div></section>}
    {step===0||!canManage?<section className="panel admin-list"><div className="panel-head"><span>Private contests</span>{canManage&&<button className="primary" onClick={newDraft}>Create contest</button>}</div>
      {contests.length===0?<p className="empty">No private contests yet.</p>:contests.map(contest=><div className="admin-row" key={contest.id}><span className="admin-row-main"><strong>{contest.title}</strong><small>{new Date(contest.starts_at).toLocaleString()}</small></span><span className="admin-status">{contest.status}</span><span>{contest.question_count} questions · {contest.invited_count} invited</span>
        {canManage&&contest.status==='DRAFT'&&<button className="secondary" disabled={busy} onClick={()=>void perform(()=>openDraft(contest.id))}>Edit</button>}
        <button className="secondary" disabled={busy} onClick={()=>window.open(`${maker?'/workspace':'/admin'}?analytics=${contest.id}`,'_blank','noopener,noreferrer')}>Evaluate in new tab ↗</button>
        {canManage&&['DRAFT','SCHEDULED'].includes(contest.status)&&<button className="secondary" disabled={busy} onClick={()=>void perform(async()=>{await api(`/assessment-contests/${contest.id}/cancel`,{method:'POST'});await reload();})}>Cancel</button>}
        {canManage&&<button className="secondary" disabled={busy} onClick={()=>void perform(async()=>{const response=await api(`/assessment-contests/${contest.id}/duplicate`,{method:'POST'});await reload();await openDraft(response.id);})}>Duplicate</button>}
        {canManage&&contest.status==='ENDED'&&<button className="secondary" disabled={busy} onClick={()=>void perform(async()=>{await api(`/assessment-contests/${contest.id}/release-results`,{method:'POST'});setNotice('Results released.');})}>Release results</button>}
      </div>)}
    </section>:<section className="panel admin-card assessment-wizard">
      <div className="admin-card-heading"><h2>{['','Basic information','Questions','Participants','Monitoring policy','Review and publish'][step]}</h2><button className="secondary" onClick={()=>setStep(0)}>My contests</button></div>
      <div className="assessment-steps">{['Information','Assessment','Invitations','Monitoring','Review'].map((label,index)=><span className={step===index+1?'active':''} key={label}>{label}</span>)}</div>
      {step===1&&<><label>Title<input value={form.title} onChange={e=>update('title',e.target.value)}/></label><label>Contest slug<input value={form.slug} onChange={e=>update('slug',e.target.value)} placeholder="technical-assessment"/></label><label>Description<textarea rows={3} value={form.description} onChange={e=>update('description',e.target.value)}/></label><label>Instructions<textarea rows={3} value={form.instructions} onChange={e=>update('instructions',e.target.value)}/></label><div className="admin-field-row"><label>Start<input type="datetime-local" value={form.startsAt} onChange={e=>update('startsAt',e.target.value)}/></label><label>End<input type="datetime-local" value={form.endsAt} onChange={e=>update('endsAt',e.target.value)}/></label></div><div className="admin-field-row"><label>Attempt duration (minutes)<input type="number" min="1" value={form.attemptDurationSeconds/60} onChange={e=>update('attemptDurationSeconds',Number(e.target.value)*60)}/></label><label>Maximum total participants<input type="number" min="1" value={form.maxParticipants} onChange={e=>update('maxParticipants',Number(e.target.value))}/></label></div><p className="admin-help">Visibility: private, invitation only.</p><button className="primary" onClick={()=>void perform(async()=>{validateBasic();setStep(2);})}>Next: questions</button></>}
      {step===2&&<><p className="admin-help">AI-assisted debugging questions include the in-workspace assistant when the question author enabled AI assistance. Optional questions can be skipped without reducing a candidate's score.</p><div className="assessment-actions"><label>Question type<select aria-label="Filter questions by type" value={questionFilter} onChange={e=>setQuestionFilter(e.target.value as QuestionFilter)}><option value="ALL">All types</option><option value="CODING">Coding</option><option value="MCQ">Multiple choice</option><option value="AI_ASSISTED">AI-assisted debugging</option><option value="REPOSITORY">Code debugging · AI off</option></select></label><label>Search questions<input aria-label="Search contest questions" value={questionSearch} onChange={e=>setQuestionSearch(e.target.value)} placeholder="Search by question name"/></label></div><div className="assessment-question-list">{visibleQuestions.map(question=>{const entry=selected.find(item=>item.problemId===question.id);return <div className="assessment-question" key={question.id}><label><input type="checkbox" checked={!!entry} onChange={e=>setSelected(items=>e.target.checked?[...items,{problemId:question.id,points:question.positive_marks??100,negativePoints:question.negative_marks??0,partialScoring:question.question_type==='REPOSITORY'||!!question.partial_scoring}]:items.filter(item=>item.problemId!==question.id))}/>{question.slug}<small>{question.visibility==='PUBLIC'?'Public':'Private'} · {questionLabel(question)}</small></label>{entry&&<div className="assessment-actions"><label>Marks<input aria-label={`Marks for ${question.slug}`} type="number" min="0" value={entry.points} onChange={e=>setSelected(items=>items.map(item=>item.problemId===question.id?{...item,points:Number(e.target.value)}:item))}/></label>{question.question_type==='MCQ'?<label>Negative<input type="number" min="0" value={entry.negativePoints||0} onChange={e=>setSelected(items=>items.map(item=>item.problemId===question.id?{...item,negativePoints:Number(e.target.value)}:item))}/></label>:<label><input type="checkbox" checked={!!entry.partialScoring} onChange={e=>setSelected(items=>items.map(item=>item.problemId===question.id?{...item,partialScoring:e.target.checked}:item))}/>Partial marks</label>}<label className="assessment-check"><input type="checkbox" checked={!!entry.isOptional} onChange={e=>setSelected(items=>items.map(item=>item.problemId===question.id?{...item,isOptional:e.target.checked}:item))}/>Optional · skippable without score loss</label></div>}</div>})}{visibleQuestions.length===0&&<p className="empty">No published questions match this filter.</p>}</div><label className="assessment-check"><input type="checkbox" checked={form.randomizeQuestions} onChange={e=>update('randomizeQuestions',e.target.checked)}/> Randomize question order</label><label className="assessment-check"><input type="checkbox" checked={form.randomizeOptions} onChange={e=>update('randomizeOptions',e.target.checked)}/> Randomize MCQ option order</label><p>{selected.length} selected · {selected.reduce((total,q)=>total+q.points,0)} possible marks · {selected.filter(q=>!q.isOptional).reduce((total,q)=>total+q.points,0)} required marks</p><div className="admin-actions"><button className="secondary" onClick={()=>setStep(1)}>Back</button><button className="primary" disabled={busy||selected.length===0} onClick={()=>void perform(async()=>{await saveDraft();setStep(3);})}>Save draft and invite</button></div></>}
      {step===3&&<><h3>Manual invitation</h3><label>Registered email or intended email<input type="email" value={email} onChange={e=>{setEmail(e.target.value);setCsv('');setPreview(null);}}/></label><label>User ID (alternative)<input value={userId} onChange={e=>{setUserId(e.target.value);setCsv('');setPreview(null);}}/></label><label>Name (optional)<input value={name} onChange={e=>{setName(e.target.value);setPreview(null);}}/></label><h3>CSV invitation import</h3><label>CSV file with email, user_id and optional name<input type="file" accept=".csv,text/csv" onChange={e=>{const file=e.target.files?.[0];if(file)void file.text().then(text=>{setCsv(text);setPreview(null);});}}/></label><button className="secondary" disabled={busy||(!csv&&!email&&!userId)} onClick={()=>void perform(importPreview)}>Preview recipients</button>
        {preview&&<><p>{preview.successful} valid or imported · {preview.failed} skipped</p><div className="assessment-question-list">{preview.rows.map(row=><div className="assessment-question" key={row.row}><span>{row.email||`Row ${row.row}`}</span><span>{row.status}{row.registered?' · Registered':''}</span><small>{row.message}</small></div>)}</div><button className="primary" disabled={busy||!preview.rows.some(row=>row.status==='VALID')} onClick={()=>void perform(importInvitations)}>Import valid recipients</button></>}
        {delivery.length>0&&<div className="assessment-delivery"><h3>Registration invitation links</h3><p>Share each link privately with its intended recipient before publishing.</p>{delivery.map(row=><label key={row.email}>{row.email}<input readOnly value={`${location.origin}/invite#${row.invitationToken}`}/></label>)}</div>}
        <h3>{invitations.length} invited participants</h3><div className="assessment-question-list">{invitations.map(invitation=><div className="assessment-question" key={invitation.id}><span>{invitation.email}</span><small>{invitation.accepted_at?'Accepted':invitation.user_id?'Registered account':invitation.delivery_status==='SENT'?'Registration email sent':invitation.delivery_status==='QUEUED'?'Registration email queued':invitation.delivery_status==='FAILED'?'Email delivery failed · share link':'Registration required'}</small></div>)}</div><div className="admin-actions"><button className="secondary" onClick={()=>setStep(2)}>Back</button><button className="primary" disabled={!invitations.length} onClick={()=>setStep(4)}>Monitoring policy</button></div></>}
      {step===4&&<><p className="admin-help">Camera analysis stays on each contestant's device. Photographs are stored privately for review.</p><label className="assessment-check"><input type="checkbox" checked={proctoring.camera} disabled onChange={e=>setProctoring(p=>e.target.checked?{...p,camera:true}:{...p,camera:false,periodicPhotos:false,facePresence:false,baseline:false})}/> Camera monitoring</label><label className="assessment-check"><input type="checkbox" checked={proctoring.tabSwitch} disabled onChange={e=>setProctoring(p=>({...p,tabSwitch:e.target.checked}))}/> Tab visibility monitoring</label><label className="assessment-check"><input type="checkbox" checked={proctoring.fullscreen} disabled onChange={e=>setProctoring(p=>({...p,fullscreen:e.target.checked}))}/> Fullscreen monitoring</label>{proctoring.camera&&<><label className="assessment-check"><input type="checkbox" checked={proctoring.facePresence} disabled onChange={e=>setProctoring(p=>({...p,facePresence:e.target.checked,baseline:e.target.checked?p.baseline:false}))}/> Face presence and multiple-face detection</label>{proctoring.facePresence&&<label className="assessment-check"><input type="checkbox" checked={proctoring.baseline} onChange={e=>setProctoring(p=>({...p,baseline:e.target.checked}))}/> Initial reference photograph and local face continuity comparison</label>}<label className="assessment-check"><input type="checkbox" checked={proctoring.periodicPhotos} onChange={e=>setProctoring(p=>({...p,periodicPhotos:e.target.checked}))}/> Periodic photographs</label>{proctoring.periodicPhotos&&<label>Photograph interval<select value={proctoring.photoInterval} onChange={e=>setProctoring(p=>({...p,photoInterval:Number(e.target.value)}))}>{Array.from({length:10},(_,i)=>(i+1)*30).map(seconds=><option key={seconds} value={seconds}>{seconds} seconds</option>)}</select></label>}<div className="admin-field-row"><label>Sampling interval (seconds)<input type="number" min="1" max="10" value={proctoring.samplingSeconds} onChange={e=>setProctoring(p=>({...p,samplingSeconds:Number(e.target.value)}))}/></label><label>Detection grace period (seconds)<input type="number" min="3" max="60" value={proctoring.graceSeconds} onChange={e=>setProctoring(p=>({...p,graceSeconds:Number(e.target.value)}))}/></label></div>{proctoring.baseline&&<div className="admin-field-row"><label>Continuity distance threshold<input type="number" min="0.4" max="0.9" step="0.05" value={proctoring.continuityThreshold} onChange={e=>setProctoring(p=>({...p,continuityThreshold:Number(e.target.value)}))}/></label><label>Incident cooldown (seconds)<input type="number" min="15" max="300" value={proctoring.incidentCooldownSeconds} onChange={e=>setProctoring(p=>({...p,incidentCooldownSeconds:Number(e.target.value)}))}/></label></div>}<label>Evidence retention (days)<input type="number" min="1" max="365" value={proctoring.retentionDays} onChange={e=>setProctoring(p=>({...p,retentionDays:Number(e.target.value)}))}/></label></>}<label>Warning threshold<input type="number" min="1" max="100" value={proctoring.warningThreshold} onChange={e=>setProctoring(p=>({...p,warningThreshold:Number(e.target.value)}))}/></label><label className="assessment-check"><input type="checkbox" checked={proctoring.reviewRequired} onChange={e=>setProctoring(p=>({...p,reviewRequired:e.target.checked}))}/> Require monitoring review</label><div className="admin-actions"><button className="secondary" onClick={()=>setStep(3)}>Back</button><button className="primary" disabled={busy} onClick={()=>void perform(async()=>{await saveDraft();setStep(5);})}>Save policy and review</button></div></>}
      {step===5&&<><h3>{form.title}</h3><p>{form.description}</p><p>{new Date(form.startsAt).toLocaleString()} – {new Date(form.endsAt).toLocaleString()}</p><p>{form.attemptDurationSeconds/60} minutes per participant · {form.maxParticipants} maximum total participants · up to 20 simultaneous</p><p>{invitations.length} invitations · {selected.length} questions · {selected.reduce((total,q)=>total+q.points,0)} possible marks · {selected.filter(q=>!q.isOptional).reduce((total,q)=>total+q.points,0)} required marks</p><p>{form.randomizeQuestions?'Randomized question order':'Fixed question order'}</p><p>{proctoring.camera?'Camera monitoring enabled':'Camera monitoring disabled'}{proctoring.periodicPhotos?` · Photographs every ${proctoring.photoInterval} seconds`:''}{proctoring.tabSwitch?' · Tab visibility monitored':''}{proctoring.fullscreen?' · Fullscreen required':''}</p><div className="assessment-question-list">{selected.map((question,index)=>{const selectedQuestion=questions.find(item=>item.id===question.problemId);return <div className="assessment-question" key={question.problemId}><span>{index+1}. {selectedQuestion?.slug||question.problemId}<small>{selectedQuestion?questionLabel(selectedQuestion):''}{question.isOptional?' · Optional — skippable without score loss':''}</small></span><span>{question.points} marks</span></div>;})}</div><div className="admin-actions"><button className="secondary" onClick={()=>setStep(4)}>Back</button><button className="primary" disabled={busy} onClick={()=>void perform(publish)}>Schedule private contest</button></div></>}
    </section>}
  </div>;
}
