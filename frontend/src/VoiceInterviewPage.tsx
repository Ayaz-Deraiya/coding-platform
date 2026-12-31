import { useEffect, useMemo, useRef, useState } from 'react';
import CandidateAiInterview from './CandidateAiInterview';

type Api = (path:string,options?:RequestInit)=>Promise<any>;
type Speaker = 'INTERVIEWER'|'CANDIDATE';
type Turn = {id:string;speaker:Speaker;content:string;created_at:string};
type Interview = {id:string;status:'ACTIVE'|'COMPLETED';duration_seconds:number;started_at:string;expires_at:string;completed_at:string|null;turns:Turn[]};
type InterviewSummary = Omit<Interview,'turns'> & {turn_count:number};
type RecognitionResult = {isFinal:boolean;length:number;[index:number]:{transcript:string}};
type RecognitionEvent = Event & {resultIndex:number;results:ArrayLike<RecognitionResult>};
type RecognitionErrorEvent = Event & {error:string};
type SpeechRecognitionLike = EventTarget & {
  continuous:boolean;
  interimResults:boolean;
  lang:string;
  processLocally?:boolean;
  onresult:((event:RecognitionEvent)=>void)|null;
  onerror:((event:RecognitionErrorEvent)=>void)|null;
  onend:(()=>void)|null;
  start:()=>void;
  stop:()=>void;
  abort:()=>void;
};
type SpeechRecognitionConstructor = (new()=>SpeechRecognitionLike)&{
  available?:(options:{langs:string[];processLocally:boolean})=>Promise<string>;
};
declare global {
  interface Window {
    SpeechRecognition?:SpeechRecognitionConstructor;
    webkitSpeechRecognition?:SpeechRecognitionConstructor;
  }
}

const recognitionLanguages=[['en-IN','English (India)'],['en-US','English (US)'],['hi-IN','Hindi'],['ta-IN','Tamil'],['te-IN','Telugu']];
const newId=()=>crypto.randomUUID();
const formatTime=(seconds:number)=>`${Math.floor(seconds/60)}:${String(seconds%60).padStart(2,'0')}`;

export default function VoiceInterviewPage({api,invitationToken}:{api:Api;invitationToken?:string}) {
  if(invitationToken)return <CandidateAiInterview api={api} token={invitationToken}/>;
  return <VoiceInterviewPreview api={api}/>;
}

function VoiceInterviewPreview({api}:{api:Api}) {
  const Recognition=window.SpeechRecognition||window.webkitSpeechRecognition;
  const [sessions,setSessions]=useState<InterviewSummary[]>([]);
  const [session,setSession]=useState<Interview|null>(null);
  const [loading,setLoading]=useState(true);
  const [busy,setBusy]=useState(false);
  const [error,setError]=useState('');
  const [notice,setNotice]=useState('');
  const [draft,setDraft]=useState('');
  const [interim,setInterim]=useState('');
  const [listening,setListening]=useState(false);
  const [speaking,setSpeaking]=useState(false);
  const [paused,setPaused]=useState(false);
  const [speechLanguage,setSpeechLanguage]=useState('en-IN');
  const [voiceUri,setVoiceUri]=useState('');
  const [rate,setRate]=useState(1);
  const [voices,setVoices]=useState<SpeechSynthesisVoice[]>([]);
  const [audioDisclosure,setAudioDisclosure]=useState(false);
  const [now,setNow]=useState(Date.now());
  const recognition=useRef<SpeechRecognitionLike|null>(null);
  const recognitionFinal=useRef('');
  const timer=useRef<number|null>(null);

  async function loadSessions() {
    const found=await api('/interviews') as InterviewSummary[];
    setSessions(found);
    return found;
  }
  async function openSession(id:string) {
    setBusy(true);setError('');setNotice('');
    try {setSession(await api(`/interviews/${id}`));}
    catch(reason){setError(reason instanceof Error?reason.message:String(reason));}
    finally{setBusy(false);}
  }
  useEffect(()=>{
    let live=true;
    void api('/interviews').then((found:InterviewSummary[])=>{
      if(!live)return;
      setSessions(found);
      const active=found.find(item=>item.status==='ACTIVE');
      if(active)void api(`/interviews/${active.id}`).then((value:Interview)=>{if(live)setSession(value);}).catch(reason=>{if(live)setError(reason instanceof Error?reason.message:String(reason));});
    }).catch(reason=>{if(live)setError(reason instanceof Error?reason.message:String(reason));})
      .finally(()=>{if(live)setLoading(false);});
    return()=>{live=false;};
  },[]);
  useEffect(()=>{
    const updateVoices=()=>setVoices(window.speechSynthesis?.getVoices()||[]);
    updateVoices();
    window.speechSynthesis?.addEventListener('voiceschanged',updateVoices);
    return()=>window.speechSynthesis?.removeEventListener('voiceschanged',updateVoices);
  },[]);
  useEffect(()=>{
    if(!session||session.status!=='ACTIVE')return;
    timer.current=window.setInterval(()=>setNow(Date.now()),1000);
    return()=>{if(timer.current!==null)window.clearInterval(timer.current);};
  },[session?.id,session?.status]);
  useEffect(()=>()=>{recognition.current?.abort();window.speechSynthesis?.cancel();},[]);

  const remaining=session?Math.max(0,Math.ceil((new Date(session.expires_at).getTime()-now)/1000)):0;
  const preferredVoices=useMemo(()=>voices.filter(voice=>voice.lang.toLowerCase().startsWith(speechLanguage.slice(0,2).toLowerCase())),[voices,speechLanguage]);
  const interviewerTurns=session?.turns.filter(turn=>turn.speaker==='INTERVIEWER')||[];

  async function startInterview() {
    setBusy(true);setError('');setNotice('');
    try {
      const created=await api('/interviews',{method:'POST'});
      setSession(created);
      await loadSessions();
      setNotice('Your private voice session is ready.');
      const welcome=(created as Interview).turns?.find(turn=>turn.speaker==='INTERVIEWER');
      if(welcome)speak(welcome.content);
    } catch(reason){setError(reason instanceof Error?reason.message:String(reason));}
    finally{setBusy(false);}
  }
  function startListening() {
    if(!Recognition){setNotice('Speech recognition is not supported by this browser. Type your response below instead.');return;}
    if(!session||session.status!=='ACTIVE'||!audioDisclosure)return;
    window.speechSynthesis?.cancel();setSpeaking(false);setPaused(false);
    const instance=new Recognition();
    instance.continuous=true;instance.interimResults=true;instance.lang=speechLanguage;
    recognitionFinal.current='';setDraft('');setInterim('');setError('');setNotice('Listening. Speak naturally; use Stop listening when you are done.');
    instance.onresult=event=>{
      let finalText='',interimText='';
      for(let index=0;index<event.results.length;index++){
        const result=event.results[index];
        if(!result?.length)continue;
        if(result.isFinal)finalText+=result[0].transcript;
        else interimText+=result[0].transcript;
      }
      recognitionFinal.current=finalText.trim();
      setDraft([finalText,interimText].filter(Boolean).join(' '));
      setInterim(interimText);
    };
    instance.onerror=event=>{
      setListening(false);
      const messages:Record<string,string>={'not-allowed':'Microphone access was denied. Allow microphone access in your browser or type your response.','service-not-allowed':'Browser speech recognition is unavailable. Type your response instead.',network:'Speech recognition lost its network connection. Retry or type your response.','no-speech':'No speech was detected. Try again or type your response.'};
      setError(messages[event.error]||`Speech recognition stopped (${event.error}). You can retry or type your response.`);
    };
    instance.onend=()=>{
      setListening(false);setInterim('');
      if(recognitionFinal.current)setDraft(current=>current||recognitionFinal.current);
    };
    recognition.current=instance;
    try{instance.start();setListening(true);}catch(reason){setListening(false);setError(reason instanceof Error?reason.message:String(reason));}
  }
  function stopListening() {
    recognition.current?.stop();
    setListening(false);
    setInterim('');
  }
  function speak(text:string) {
    if(!window.speechSynthesis){setError('Text-to-speech is not available in this browser.');return;}
    window.speechSynthesis.cancel();
    const utterance=new SpeechSynthesisUtterance(text);
    utterance.lang=speechLanguage;utterance.rate=rate;
    const voice=voices.find(candidate=>candidate.voiceURI===voiceUri)||preferredVoices[0];
    if(voice)utterance.voice=voice;
    utterance.onstart=()=>{setSpeaking(true);setPaused(false);};
    utterance.onend=()=>{setSpeaking(false);setPaused(false);};
    utterance.onerror=event=>{setSpeaking(false);setPaused(false);if(event.error!=='canceled'&&event.error!=='interrupted')setError(`Speech playback failed (${event.error}).`);};
    window.speechSynthesis.speak(utterance);
  }
  async function saveResponse() {
    const content=draft.trim();
    if(!session||!content||session.status!=='ACTIVE')return;
    setBusy(true);setError('');setNotice('');
    try {
      const updated=await api(`/interviews/${session.id}/turns`,{method:'POST',body:JSON.stringify({clientTurnId:newId(),content})});
      setSession(updated);setDraft('');setInterim('');recognitionFinal.current='';setNotice('Response saved to your private interview transcript.');
      await loadSessions();
    } catch(reason){setError(reason instanceof Error?reason.message:String(reason));}
    finally{setBusy(false);}
  }
  async function finishInterview() {
    if(!session||session.status!=='ACTIVE')return;
    if(draft.trim()&&!window.confirm('Your unsaved response will not be included. Finish the interview anyway?'))return;
    stopListening();window.speechSynthesis?.cancel();setSpeaking(false);
    setBusy(true);setError('');
    try{setSession(await api(`/interviews/${session.id}/complete`,{method:'POST'}));await loadSessions();setNotice('Interview session completed.');}
    catch(reason){setError(reason instanceof Error?reason.message:String(reason));}
    finally{setBusy(false);}
  }
  async function deleteInterview() {
    if(!session||!window.confirm('Permanently delete this interview and its transcript? This cannot be undone.'))return;
    setBusy(true);setError('');
    try{await api(`/interviews/${session.id}`,{method:'DELETE'});setSession(null);setDraft('');setInterim('');await loadSessions();setNotice('Interview and transcript deleted.');}
    catch(reason){setError(reason instanceof Error?reason.message:String(reason));}
    finally{setBusy(false);}
  }

  if(loading)return <section className="panel empty">Loading interview sessions…</section>;
  return <div className="voice-interview">
    {error&&<div className="message" role="alert">{error}</div>}
    {notice&&<div className="message voice-notice" role="status">{notice}</div>}
    <section className="voice-preview-notice" role="note">
      <strong>Voice foundation preview</strong>
      <p>Speech recognition and spoken prompts work in supported browsers. Dynamic AI follow-up questions, resume analysis, and coding exercises are not part of this milestone. Browser speech recognition may process audio through the browser provider; this application saves transcript text, not microphone recordings.</p>
    </section>
    {!session?<section className="panel voice-start-card">
      <div className="voice-orb" aria-hidden="true"><span>OJ</span></div>
      <span className="admin-kicker">60-MINUTE SESSION</span>
      <h2>Try the voice interview foundation</h2>
      <p>Start a private session to test speech recognition, spoken prompts, and transcript recovery. You can also respond by typing.</p>
      <button className="primary" disabled={busy} onClick={()=>void startInterview()}>{busy?'Starting…':'Start voice session'}</button>
      {sessions.length>0&&<div className="voice-history"><h3>Previous sessions</h3>{sessions.map(item=><button className="voice-history-item" key={item.id} onClick={()=>void openSession(item.id)} disabled={busy}><span><strong>{new Date(item.started_at).toLocaleString()}</strong><small>{item.turn_count} transcript entries · {item.status==='ACTIVE'?'In progress':'Completed'}</small></span><span>Open →</span></button>)}</div>}
    </section>:<>
      <div className="voice-dashboard">
        <section className="panel voice-main-card">
          <div className="voice-session-heading"><div><span className="admin-kicker">VOICE INTERVIEW PREVIEW</span><h2>{session.status==='ACTIVE'?'Conversation':'Session transcript'}</h2></div><span className={`voice-state ${listening?'listening':speaking?'speaking':paused?'paused':'ready'}`} aria-live="polite">{listening?'Listening':speaking?'Speaking':paused?'Paused':session.status==='COMPLETED'?'Completed':'Ready'}</span></div>
          <div className={`voice-visualizer${listening?' is-listening':''}${speaking?' is-speaking':''}`} role="img" aria-label={listening?'Microphone is listening':speaking?'Interviewer is speaking':'Voice is idle'}><div className="voice-orb"><span>OJ</span></div><div className="voice-wave" aria-hidden="true">{Array.from({length:24},(_,index)=><i key={index}/>)}</div></div>
          <div className="voice-progress"><div><span>Time remaining</span><strong>{session.status==='ACTIVE'?formatTime(remaining):'Finished'}</strong></div><div><span>Session started</span><strong>{new Date(session.started_at).toLocaleTimeString()}</strong></div><div><span>Transcript entries</span><strong>{session.turns.length}</strong></div></div>
          {session.status==='ACTIVE'&&remaining===0&&<p className="voice-time-notice" role="status">The planned hour has elapsed. You can finish your current response and end the session when ready.</p>}
          <div className="voice-controls">
            {listening?<button className="secondary" onClick={stopListening}>Stop listening</button>:<button className="primary" disabled={session.status!=='ACTIVE'||busy||!Recognition||!audioDisclosure} onClick={startListening}>{Recognition?'Start listening':'Speech input unavailable'}</button>}
            {speaking&&!paused?<button className="secondary" onClick={()=>{window.speechSynthesis.pause();setPaused(true);}}>Pause speech</button>:paused?<button className="secondary" onClick={()=>{window.speechSynthesis.resume();setPaused(false);}}>Resume speech</button>:null}
            {(speaking||paused)&&<button className="secondary" onClick={()=>{window.speechSynthesis.cancel();setSpeaking(false);setPaused(false);}}>Stop speech</button>}
            {session.status==='ACTIVE'&&<button className="secondary" disabled={busy} onClick={()=>void finishInterview()}>End session</button>}
          </div>
          <label className="voice-disclosure"><input type="checkbox" checked={audioDisclosure} onChange={event=>setAudioDisclosure(event.target.checked)}/><span>I understand browser speech recognition may process audio through my browser’s speech service. The app stores transcript text, not microphone recordings.</span></label>
          <div className="voice-settings">
            <label>Recognition language<select value={speechLanguage} onChange={event=>setSpeechLanguage(event.target.value)}>{recognitionLanguages.map(([code,label])=><option value={code} key={code}>{label}</option>)}</select></label>
            <label>Spoken voice<select value={voiceUri} onChange={event=>setVoiceUri(event.target.value)}><option value="">Browser default</option>{preferredVoices.map(voice=><option key={voice.voiceURI} value={voice.voiceURI}>{voice.name} · {voice.lang}</option>)}</select></label>
            <label>Speech speed <span>{rate.toFixed(1)}×</span><input type="range" min="0.75" max="1.25" step="0.05" value={rate} onChange={event=>setRate(Number(event.target.value))}/></label>
          </div>
        </section>
        <aside className="panel voice-transcript-panel">
          <div className="panel-head"><span>Live transcript</span><span>{listening?interim?'Transcribing…':'Listening…':'Saved privately'}</span></div>
          <div className="voice-transcript" aria-live="polite">{session.turns.map(turn=><article className={`voice-turn ${turn.speaker.toLowerCase()}`} key={turn.id}><div><strong>{turn.speaker==='INTERVIEWER'?'Interviewer prompt':'You'}</strong><time>{new Date(turn.created_at).toLocaleTimeString()}</time>{turn.speaker==='INTERVIEWER'&&<button className="voice-speak-button" onClick={()=>speak(turn.content)} aria-label="Read interviewer prompt aloud">▶ Listen</button>}</div><p>{turn.content}</p></article>)}{draft&&<article className="voice-turn candidate draft"><div><strong>Your response · unsaved</strong><span>{interim?'Live transcription':''}</span></div><p>{draft}</p></article>}</div>
          {session.status==='ACTIVE'&&<div className="voice-response-form"><label htmlFor="voice-response">Review or type your response</label><textarea id="voice-response" rows={4} maxLength={10000} value={draft} onChange={event=>setDraft(event.target.value)} placeholder={listening?'Your words will appear here…':'Speak with the microphone or type here…'}/><div><small>{draft.length}/10,000 characters</small><button className="primary" disabled={busy||!draft.trim()} onClick={()=>void saveResponse()}>{busy?'Saving…':'Save response'}</button></div></div>}
          <div className="voice-transcript-actions"><button className="secondary" disabled={busy} onClick={()=>void deleteInterview()}>Delete transcript</button></div>
        </aside>
      </div>
      {interviewerTurns.length>0&&<details className="panel voice-history-details"><summary>Session history</summary>{session.status==='COMPLETED'&&<button className="primary" disabled={busy} onClick={()=>void startInterview()}>Start another voice session</button>}{sessions.filter(item=>item.id!==session.id).map(item=><button className="voice-history-item" key={item.id} disabled={busy} onClick={()=>void openSession(item.id)}><span><strong>{new Date(item.started_at).toLocaleString()}</strong><small>{item.turn_count} entries · {item.status}</small></span><span>Open →</span></button>)}</details>}
    </>}
  </div>;
}
