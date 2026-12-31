import { lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { analyze } from './faceAnalysis';
import './candidate-interview.css';

type Api = (path:string,options?:RequestInit)=>Promise<any>;
type Turn = {
  id:string;client_turn_id:string;speaker:'INTERVIEWER'|'CANDIDATE';content:string;created_at:string;
  turn_type?:'CONVERSATION'|'CODE'|'CODE_RESPONSE'|'CLARIFICATION';metadata_json?:string;responds_to_turn_id?:string|null;
};
type Session = {
  id:string;status:'ACTIVE'|'COMPLETED';duration_seconds:number;estimated_minutes:number|null;
  started_at:string;expires_at:string;completed_at:string|null;turns:Turn[];
  question_generation_phase?:string|null;
  question_generation_status:'PENDING'|'GENERATING'|'READY'|'FAILED';question_generation_error:string|null;
};
type Invitation = {
  candidate_name:string;role_title:string;status:string;duration_seconds:number;expires_at:string;
  monitoring_consented?:boolean;session:Session|Record<string,never>;
};
type CodeRun = {id:string;turn_id:string;state:'QUEUED'|'LEASED'|'FINISHED';verdict:string|null;actual_output:string|null;error_output:string|null};
type QuestionMetadata = {coding_task?:string;language_profile?:string;language_choice?:boolean;function_exercise?:string;starter_code?:string};
type MonitoringType =
  |'TAB_HIDDEN'|'FULLSCREEN_EXIT'|'CAMERA_INTERRUPTED'|'MICROPHONE_INTERRUPTED'
  |'LOW_LIGHT'|'FACE_ABSENCE'|'MULTIPLE_FACES'
  |'SPEECH_RECOGNITION_INTERRUPTED';
type MonitoringEvent = {
  id:string;type:MonitoringType;startedAt:number;endedAt:number;confidence?:number;imageQuality?:number;
};
const progressError='Connection interrupted. Reconnecting to the interview…';
const runError='Connection interrupted. Retrying the test result…';
const newId=()=>crypto.randomUUID();
const metadataOf=(turn?:Turn):QuestionMetadata=>{
  if(!turn?.metadata_json)return {};
  try{return JSON.parse(turn.metadata_json) as QuestionMetadata;}catch{return {};}
};
const loadEditor=()=>import('./InterviewEditor');
const SolutionEditor=lazy(loadEditor);

function pollUntilDone(read:(signal:AbortSignal)=>Promise<boolean>,onError:()=>void,firstDelay:number) {
  const controller=new AbortController();
  let delay=firstDelay;
  let failures=0;
  let timer=window.setTimeout(check,delay);
  async function check() {
    try {
      if(await read(controller.signal)||controller.signal.aborted)return;
      failures=0;
      delay=Math.min(1800,Math.round(delay*1.5));
    } catch {
      if(controller.signal.aborted)return;
      if(++failures===3)onError();
      delay=Math.min(6000,delay*2);
    }
    timer=window.setTimeout(check,delay);
  }
  return ()=>{controller.abort();window.clearTimeout(timer);};
}

function ProblemText({text}:{text:string}) {
  const blocks=text.replace(/\r\n?/g,'\n').split(/^(?=(?:#{1,4}\s*)?(?:your function|returns|input(?: format)?|output(?: format)?|constraints|examples?(?: \d+)?|sample (?:input|output)(?: \d+)?|notes?|explanation|follow[- ]up|hints?)\s*(?:\([^\n)]*\))?\s*:?\s*$)/gim);
  return <>{blocks.map((block,index)=>{
    const [first,...rest]=block.trim().split('\n');
    const heading=index>0||/^#{1,4} /.test(first);
    const body=heading?rest.join('\n').trim():block.trim();
    return <div key={index}>
      {heading&&<h3>{first.replace(/^#{1,4}\s*|:$/g,'')}</h3>}
      {body&&(/^(?:returns|sample (input|output)|example( [0-9]+)?$)/i.test(first.trim())?<pre>{body}</pre>:<p>{body}</p>)}
    </div>;
  })}</>;
}

const languageName=(profile?:string)=>{
  if(profile==='python3')return 'Python 3';
  if(profile==='java21')return 'Java 21';
  if(profile==='c17-gcc')return 'C17';
  if(profile==='cpp20-gcc')return 'C++20';
  return 'Choose a language';
};
export function preferredVoice(voices:SpeechSynthesisVoice[]) {
  const local=voices.filter(voice=>voice.localService&&/^en[-_]/i.test(voice.lang));
  const female=local.filter(voice=>/\b(female|zira|aria|jenny|samantha|victoria|karen|moira|tessa|veena|susan|hazel|ava|allison|serena|fiona|nicky|heera|neerja|sonia|natasha|sara)\b/i.test(voice.name));
  const us=(voice:SpeechSynthesisVoice)=>/^en[-_]us/i.test(voice.lang);
  return female.find(us)||female[0]||local.find(us)||local[0];
}
const localUsVoice=()=>preferredVoice(window.speechSynthesis?.getVoices()||[]);
async function waitForLocalUsVoice() {
  const current=localUsVoice();
  if(current)return current;
  const synthesis=window.speechSynthesis;
  if(!synthesis)return null;
  await new Promise<void>(resolve=>{
    const timeout=window.setTimeout(done,1200);
    function done() {
      window.clearTimeout(timeout);
      synthesis.removeEventListener('voiceschanged',done);
      resolve();
    }
    synthesis.addEventListener('voiceschanged',done,{once:true});
  });
  return localUsVoice()||null;
}

export default function CandidateAiInterview({api,token}:{api:Api;token:string}) {
  const Recognition=window.SpeechRecognition||window.webkitSpeechRecognition;
  const [invitation,setInvitation]=useState<Invitation|null>(null);
  const [session,setSession]=useState<Session|null>(null);
  const [loading,setLoading]=useState(true);
  const [busy,setBusy]=useState(false);
  const [startingInterview,setStartingInterview]=useState(false);
  const [error,setError]=useState('');
  const [notice,setNotice]=useState('');
  const [aiConsent,setAiConsent]=useState(false);
  const [speechConsent,setSpeechConsent]=useState(false);
  const [monitoringConsent,setMonitoringConsent]=useState(false);
  const [joined,setJoined]=useState(false);
  const [deviceReady,setDeviceReady]=useState(false);
  const [localVoice,setLocalVoice]=useState<SpeechSynthesisVoice|null>(null);
  const [cameraStream,setCameraStream]=useState<MediaStream|null>(null);
  const [cameraWarning,setCameraWarning]=useState('');
  const [blockedReason,setBlockedReason]=useState('');
  const [monitoringSyncError,setMonitoringSyncError]=useState(false);
  const [fullscreen,setFullscreen]=useState(false);
  const [draft,setDraft]=useState('');
  const codeDraft=useRef('');
  const [hasCode,setHasCode]=useState(false);
  const [wrapCode,setWrapCode]=useState(false);
  const [showHistory,setShowHistory]=useState(false);
  const [staleRun,setStaleRun]=useState(false);
  const testedSource=useRef('');
  const setCodeDraft=useCallback((value:string)=>{
    codeDraft.current=value;
    setHasCode(Boolean(value.trim()));
    setStaleRun(value!==testedSource.current);
  },[]);
  const editCode=useCallback((value:string)=>{
    setCodeDraft(value);
    setCodeTouched(true);
  },[setCodeDraft]);
  const [codeTouched,setCodeTouched]=useState(false);
  const [listening,setListening]=useState(false);
  const [speaking,setSpeaking]=useState(false);
  const [run,setRun]=useState<CodeRun|null>(null);
  const [runBusy,setRunBusy]=useState(false);
  const [clarificationDraft,setClarificationDraft]=useState('');
  const [clarificationBusy,setClarificationBusy]=useState(false);
  const [liveTranscript,setLiveTranscript]=useState('');
  const recognition=useRef<InstanceType<NonNullable<typeof window.SpeechRecognition>>|null>(null);
  const videoRef=useRef<HTMLVideoElement|null>(null);
  const interviewRootRef=useRef<HTMLDivElement|null>(null);
  const conversationRef=useRef<HTMLDivElement|null>(null);
  const cameraStreamRef=useRef<MediaStream|null>(null);
  const pendingTurnId=useRef('');
  const sessionRef=useRef<Session|null>(null);
  const busyRef=useRef(false);
  const listeningRef=useRef(false);
  const blockedReasonRef=useRef('');
  const monitoringAllowedRef=useRef(false);
  const fullscreenWasActiveRef=useRef(false);
  const hiddenSinceRef=useRef<number|null>(null);
  const monitoringQueue=useRef<MonitoringEvent[]>([]);
  const flushingMonitoring=useRef<Promise<void>|null>(null);
  const incidentState=useRef(new Map<MonitoringType,{startedAt:number;count:number;reported:boolean}>());
  const answerTimer=useRef<number|null>(null);
  const draftRef=useRef('');
  const lastSpokenQuestion=useRef('');
  const playback=useRef<SpeechSynthesisUtterance|null>(null);
  const playbackTimer=useRef<number|null>(null);
  const [playbackDelayed,setPlaybackDelayed]=useState(false);
  const [submissionPending,setSubmissionPending]=useState(false);
  const [waitingSeconds,setWaitingSeconds]=useState(0);
  const [agentPhase,setAgentPhase]=useState('');
  const currentQuestion=useMemo(()=>{
    let question:Turn|undefined;
    for(const turn of session?.turns||[]) {
      if(turn.speaker==='INTERVIEWER'&&turn.turn_type!=='CLARIFICATION')question=turn;
      // Old clients may receive a transcript without the response link. A later
      // interviewer question always supersedes the previous coding workspace.
      if(question?.turn_type==='CODE'&&turn.speaker==='CANDIDATE'&&turn.turn_type==='CODE_RESPONSE'
          &&(!turn.responds_to_turn_id||turn.responds_to_turn_id===question.id))question=undefined;
    }
    return question;
  },[session?.turns]);
  const latestInterviewerTurn=useMemo(()=>[...(session?.turns||[])].reverse()
    .find(turn=>turn.speaker==='INTERVIEWER'),[session?.turns]);
  const questionMetadata=useMemo(()=>metadataOf(currentQuestion),[currentQuestion?.id,currentQuestion?.metadata_json]);
  const codingQuestion=currentQuestion?.turn_type==='CODE';

  async function request(path:string,options:RequestInit={}) {
    const headers=new Headers(options.headers);
    headers.set('X-Interview-Token',token);
    const timeout=AbortSignal.timeout(path==='/code-complete'?15000:30000);
    const signal=options.signal?AbortSignal.any([timeout,options.signal]):timeout;
    try {
      return await api(`/interviews/invitations${path}`,{...options,headers,signal});
    } catch(reason) {
      if(timeout.aborted&&path==='/code-complete')throw new Error('Submission confirmation timed out. Your code is here. Select Complete again to check the saved submission.');
      throw reason;
    }
  }

  useEffect(()=>{sessionRef.current=session;},[session]);
  useEffect(()=>{cameraStreamRef.current=cameraStream;},[cameraStream]);
  useEffect(()=>{blockedReasonRef.current=blockedReason;},[blockedReason]);

  useEffect(()=>{
    let live=true;
    const controller=new AbortController();
    void request('',{signal:controller.signal,cache:'no-store'}).then((result:Invitation)=>{
      if(!live)return;
      setInvitation(result);
      setMonitoringConsent(result.monitoring_consented===true);
      const loaded=result.session as Session;
      if(loaded?.id) {
        sessionRef.current=loaded;
        setSession(loaded);
        if(loaded.status==='ACTIVE')setAiConsent(true);
      }
    }).catch(reason=>{if(live)setError(reason instanceof Error?reason.message:String(reason));})
      .finally(()=>{if(live)setLoading(false);});
    return()=>{live=false;controller.abort();};
  },[token]);

  useEffect(()=>{
    if(!codingQuestion)return;
    setShowHistory(false);
    setClarificationDraft('');
    setCodeDraft(questionMetadata.starter_code||'');
    setCodeTouched(false);
    setRun(null);
  },[currentQuestion?.id]);

  useEffect(()=>{
    const conversation=conversationRef.current;
    if(!conversation||codingQuestion&&!showHistory)return;
    if(typeof conversation.scrollTo==='function') {
      conversation.scrollTo({top:conversation.scrollHeight,behavior:'smooth'});
    } else {
      conversation.scrollTop=conversation.scrollHeight;
    }
  },[session?.turns.length,codingQuestion,showHistory]);

  useEffect(()=>{
    if(!cameraStream||!videoRef.current)return;
    const video=videoRef.current;
    video.srcObject=cameraStream;
    void video.play().catch(()=>setCameraWarning('The camera preview could not start. Recheck camera access before resuming.'));
    const track=cameraStream.getVideoTracks()[0];
    const onEnded=()=>{
      setDeviceReady(false);
      setBlockedReason('Camera access was interrupted. Recheck your camera before continuing.');
      stopListening();
      window.speechSynthesis?.cancel();
      setSpeaking(false);
      enqueueMonitoring('CAMERA_INTERRUPTED');
    };
    track?.addEventListener('ended',onEnded);
    return()=>track?.removeEventListener('ended',onEnded);
  },[cameraStream,session?.id,deviceReady,joined]);

  useEffect(()=>{
    if(!joined||!session||session.status!=='ACTIVE'||!cameraStream||!deviceReady||blockedReason)return;
    const video=videoRef.current;
    if(!video)return;
    let cancelled=false;
    let analyzing=false;
    const timer=window.setInterval(async()=>{
      if(cancelled||analyzing||video.readyState<2)return;
      analyzing=true;
      try {
        const result=await analyze(video,false,false,true);
        if(cancelled)return;
        const now=Date.now();
        const warnings:string[]=[];
        const observe=(type:MonitoringType,active:boolean,threshold:number,confidence?:number,imageQuality?:number)=>{
          const previous=incidentState.current.get(type);
          if(!active) {
            incidentState.current.delete(type);
            return;
          }
          const incident=previous||{startedAt:now,count:0,reported:false};
          incident.count++;
          if(incident.count>=threshold&&!incident.reported) {
            incident.reported=true;
            enqueueMonitoring(type,incident.startedAt,now,confidence,imageQuality);
          }
          incidentState.current.set(type,incident);
        };
        const lowLight=result.brightness<.16;
        observe('LOW_LIGHT',lowLight,2,undefined,result.quality);
        if(lowLight)warnings.push('Lighting is low. Improve the room lighting if possible.');
        const noFace=result.faces===0&&result.quality>=.45;
        observe('FACE_ABSENCE',noFace,4,undefined,result.quality);
        if(incidentState.current.get('FACE_ABSENCE')?.reported)warnings.push('Check the camera preview. Your face has been out of view for several seconds.');
        const multipleFaces=result.faces>1&&result.quality>=.45;
        observe('MULTIPLE_FACES',multipleFaces,2,undefined,result.quality);
        if(multipleFaces)warnings.push('More than one person appears to be in the camera frame.');
        setCameraWarning(warnings.join(' '));
      } catch {
        setCameraWarning('Camera checks are temporarily unavailable. Ensure your face is clearly visible before continuing.');
      } finally {analyzing=false;}
    },4000);
    return()=>{cancelled=true;window.clearInterval(timer);};
  },[session?.id,session?.status,cameraStream,deviceReady,blockedReason,joined]);

  useEffect(()=>{
    const onVisibility=()=>{
      if(document.hidden) {
        if(hiddenSinceRef.current===null)hiddenSinceRef.current=Date.now();
        pauseFor('The interview paused while this page was hidden. Return here and resume to continue.');
      } else if(hiddenSinceRef.current!==null) {
        enqueueMonitoring('TAB_HIDDEN',hiddenSinceRef.current,Date.now());
        hiddenSinceRef.current=null;
      }
    };
    const onFullscreen=()=>{
      const active=Boolean(document.fullscreenElement);
      setFullscreen(active);
      if(active)fullscreenWasActiveRef.current=true;
      else if(fullscreenWasActiveRef.current&&sessionRef.current?.status==='ACTIVE') {
        fullscreenWasActiveRef.current=false;
        enqueueMonitoring('FULLSCREEN_EXIT');
        pauseFor('The interview paused because full screen was exited. Resume in full screen to continue.');
      }
    };
    document.addEventListener('visibilitychange',onVisibility);
    document.addEventListener('fullscreenchange',onFullscreen);
    return()=>{
      document.removeEventListener('visibilitychange',onVisibility);
      document.removeEventListener('fullscreenchange',onFullscreen);
    };
  },[]);

  useEffect(()=>{
    if(!session||session.status!=='ACTIVE')return;
    const timer=window.setInterval(()=>void flushMonitoring(),5000);
    return()=>window.clearInterval(timer);
  },[session?.id,session?.status]);

  useEffect(()=>()=> {
    listeningRef.current=false;
    recognition.current?.abort();
    playback.current=null;
    if(playbackTimer.current!==null)window.clearTimeout(playbackTimer.current);
    window.speechSynthesis?.cancel();
    cameraStreamRef.current?.getTracks().forEach(track=>track.stop());
  },[]);

  useEffect(()=>{
    setWaitingSeconds(0);
    setAgentPhase('');
    if(!joined||session?.status!=='ACTIVE'||!['PENDING','GENERATING'].includes(session.question_generation_status))return;
    const started=Date.now();
    const timer=window.setInterval(()=>setWaitingSeconds(Math.floor((Date.now()-started)/1000)),1000);
    return()=>window.clearInterval(timer);
  },[session?.id,session?.status,session?.turns.length,session?.question_generation_status,joined]);

  useEffect(()=>{
    if(!joined||!session||session.status!=='ACTIVE'
        ||!['PENDING','GENERATING'].includes(session.question_generation_status))return;
    return pollUntilDone(async signal=>{
      const result=await request('/progress',{signal,cache:'no-store'});
      if(signal.aborted||busyRef.current)return signal.aborted;
      setError(error=>error===progressError?'':error);
      if(result.pending) {
        setAgentPhase(result.phase||'INTERVIEWER');
        return false;
      }
      const updated=result.session as Session;
      if(!updated?.id)throw new Error('Interview progress unavailable');
      if(sessionRef.current?.id!==session.id||sessionRef.current?.status!=='ACTIVE')return true;
      sessionRef.current=updated;
      setSession(updated);
      setInvitation(result);
      setAgentPhase('');
      return true;
    },()=>setError(progressError),450);
  },[session?.id,session?.status,session?.question_generation_status,joined]);

  useEffect(()=>{
    if(!joined||!deviceReady||!localVoice||blockedReason||session?.status!=='ACTIVE'
        ||session.question_generation_status!=='READY'||!latestInterviewerTurn
        ||lastSpokenQuestion.current===latestInterviewerTurn.id)return;
    lastSpokenQuestion.current=latestInterviewerTurn.id;
    speakQuestion(latestInterviewerTurn);
  },[latestInterviewerTurn?.id,session?.status,session?.question_generation_status,deviceReady,localVoice,joined,blockedReason]);

  function enqueueMonitoring(type:MonitoringType,startedAt=Date.now(),endedAt=Date.now(),confidence?:number,imageQuality?:number) {
    if(!monitoringAllowedRef.current||sessionRef.current?.status!=='ACTIVE')return;
    monitoringQueue.current.push({id:newId(),type,startedAt,endedAt,confidence,imageQuality});
    void flushMonitoring();
  }

  async function flushMonitoring() {
    if(flushingMonitoring.current)return flushingMonitoring.current;
    if(!monitoringQueue.current.length||sessionRef.current?.status!=='ACTIVE')return;
    const operation=(async()=>{
      while(monitoringQueue.current.length&&sessionRef.current?.status==='ACTIVE') {
        const batch=monitoringQueue.current.slice(0,50);
        try {
          await request('/monitoring-events',{method:'POST',body:JSON.stringify({events:batch})});
          monitoringQueue.current.splice(0,batch.length);
          setMonitoringSyncError(false);
        } catch {
          setMonitoringSyncError(true);
          return;
        }
      }
    })();
    flushingMonitoring.current=operation;
    try {await operation;}
    finally {if(flushingMonitoring.current===operation)flushingMonitoring.current=null;}
  }

  function clearAnswerTimer() {
    if(answerTimer.current!==null)window.clearTimeout(answerTimer.current);
    answerTimer.current=null;
  }

  function updateDraft(value:string) {
    draftRef.current=value;
    setDraft(value);
  }

  function stopListening() {
    listeningRef.current=false;
    const previous=recognition.current;
    recognition.current=null;
    previous?.stop();
    setListening(false);
    clearAnswerTimer();
  }

  function pauseFor(reason:string) {
    if(sessionRef.current?.status!=='ACTIVE')return;
    blockedReasonRef.current=reason;
    setBlockedReason(reason);
    stopListening();
    cancelPlayback();
  }

  async function checkDevices() {
    setBusy(true);setError('');setNotice('');
    void loadEditor().catch(()=>{});
    try {
      if(!Recognition)throw new Error('This browser does not support speech recognition. Use a supported browser to continue.');
      if(!Recognition.available)throw new Error('US English speech recognition is unavailable in this browser.');
      const voiceReady=waitForLocalUsVoice();
      const availability=await Recognition.available({langs:['en-US'],processLocally:true});
      if(availability!=='available')throw new Error(availability==='downloadable'||availability==='downloading'
        ?'US English speech recognition is not ready. Install the required language support, then check your devices again.'
        :'US English speech recognition is unavailable in this browser.');
      const probe=new Recognition();
      if(!('processLocally' in probe))throw new Error('This browser does not support the required speech recognition feature.');
      probe.processLocally=true;
      probe.lang='en-US';
      probe.abort();
      const voice=await voiceReady;
      if(!voice)throw new Error('Enable a English voice, then check your devices again.');
      if(cameraStreamRef.current?.getVideoTracks().some(track=>track.readyState==='live')) {
        setLocalVoice(voice);
        setDeviceReady(true);
        setCameraWarning('');
        setBlockedReason('');
        setNotice('Camera, microphone permission, speech recognition, and English voice are ready.');
        return;
      }
      if(!navigator.mediaDevices?.getUserMedia)throw new Error('Camera and microphone access are not available in this browser.');
      const stream=await navigator.mediaDevices.getUserMedia({video:{facingMode:'user',width:{ideal:640},height:{ideal:480},frameRate:{ideal:15}},audio:true});
      if(!stream.getVideoTracks().some(track=>track.readyState==='live')) {
        stream.getTracks().forEach(track=>track.stop());
        throw new Error('A live camera is required for this interview.');
      }
      stream.getAudioTracks().forEach(track=>track.stop());
      setCameraStream(stream);
      setLocalVoice(voice);
      setDeviceReady(true);
      setCameraWarning('');
      setBlockedReason('');
      setNotice('Camera, microphone permission, speech recognition, and English voice are ready.');
    } catch(reason) {
      setDeviceReady(false);
      setError(reason instanceof Error?reason.message:String(reason));
    } finally {setBusy(false);}
  }

  async function enterFullscreen() {
    if(document.fullscreenElement)return;
    const target=interviewRootRef.current;
    if(!target?.requestFullscreen)throw new Error('Full screen is not supported by this browser.');
    await target.requestFullscreen();
    fullscreenWasActiveRef.current=true;
    setFullscreen(true);
  }

  async function startOrResume() {
    if(!aiConsent||!speechConsent||!monitoringConsent||!deviceReady||!cameraStream) {
      setError('Complete all consent and device checks before starting.');
      return;
    }
    setBusy(true);busyRef.current=true;setStartingInterview(!session);setError('');setNotice('');
    try {
      await enterFullscreen();
      const result=await request('/start',{method:'POST',body:JSON.stringify({
        consent:true,monitoringConsent:true
      })}) as Invitation;
      const active=result.session as Session;
      sessionRef.current=active;
      setInvitation(result);setSession(active);setJoined(true);
      monitoringAllowedRef.current=true;
      blockedReasonRef.current='';
      setBlockedReason('');
      setNotice('');
    } catch(reason) {
      setError(reason instanceof Error?reason.message:String(reason));
      if(!sessionRef.current) {
        fullscreenWasActiveRef.current=false;
        if(document.fullscreenElement)void document.exitFullscreen();
      }
    } finally {setBusy(false);busyRef.current=false;setStartingInterview(false);}
  }

  function startListening(preserveAnswerTimer=false) {
    if(!Recognition||sessionRef.current?.status!=='ACTIVE'||blockedReasonRef.current)return;
    listeningRef.current=false;
    const previous=recognition.current;
    recognition.current=null;
    previous?.stop();
    if(!preserveAnswerTimer)clearAnswerTimer();
    setListening(false);
    const instance=new Recognition();
    if(!('processLocally' in instance)) {
      pauseFor('Speech recognition is unavailable. The interview is paused; check your browser support before resuming.');
      return;
    }
    instance.processLocally=true;
    instance.continuous=true;
    instance.interimResults=true;
    instance.lang='en-US';
    const previousDraft=draftRef.current.trim();
    instance.onresult=event=>{
      if(recognition.current!==instance||!listeningRef.current)return;
      const transcript=Array.from(event.results).map(result=>result[0]?.transcript||'').filter(Boolean).join(' ').trim();
      if(transcript) {
        const combined=[previousDraft,transcript].filter(Boolean).join(' ');
        updateDraft(combined);
        setLiveTranscript(combined);
      }
    };
    instance.onerror=event=>{
      if(recognition.current!==instance||!listeningRef.current)return;
      if(event.error==='no-speech'||event.error==='aborted')return;
      enqueueMonitoring('SPEECH_RECOGNITION_INTERRUPTED');
      enqueueMonitoring('MICROPHONE_INTERRUPTED');
      pauseFor(event.error==='not-allowed'
        ?'Microphone access was interrupted. Allow microphone access, then resume the interview.'
        :'Speech recognition was interrupted. The interview is paused; check browser support before resuming.');
    };
    instance.onend=()=>{
      if(recognition.current!==instance)return;
      if(listeningRef.current&&!blockedReasonRef.current&&sessionRef.current?.status==='ACTIVE') {
        if(recognition.current===instance)recognition.current=null;
        setListening(false);
        window.setTimeout(()=>{
          if(!listeningRef.current||recognition.current||blockedReasonRef.current||sessionRef.current?.status!=='ACTIVE')return;
          startListening(true);
        },250);
      } else setListening(false);
    };
    recognition.current=instance;
    listeningRef.current=true;
    try {
      instance.start();
      setListening(true);
      setError('');
    } catch(reason) {
      listeningRef.current=false;
      setListening(false);
      enqueueMonitoring('MICROPHONE_INTERRUPTED');
      pauseFor(reason instanceof Error?reason.message:'Speech recognition could not start.');
    }
  }

  function cancelPlayback() {
    playback.current=null;
    if(playbackTimer.current!==null)window.clearTimeout(playbackTimer.current);
    playbackTimer.current=null;
    window.speechSynthesis?.cancel();
    setSpeaking(false);
  }

  function listenToAnswer() {
    cancelPlayback();
    setPlaybackDelayed(false);
    if(!codingQuestion&&!generationActive&&!busyRef.current&&!blockedReasonRef.current)startListening(true);
  }

  function speakQuestion(turn:Turn) {
    if(blockedReasonRef.current||sessionRef.current?.status!=='ACTIVE')return;
    stopListening();
    cancelPlayback();
    setPlaybackDelayed(false);
    const speech=window.speechSynthesis;
    if(!speech||!localVoice) {
      setPlaybackDelayed(true);
      if(!codingQuestion)startListening(true);
      return;
    }
    const utterance=new SpeechSynthesisUtterance(turn.content);
    playback.current=utterance;
    utterance.voice=localUsVoice()||localVoice;
    utterance.lang=utterance.voice.lang;
    utterance.rate=1;
    const done=(delayed:boolean)=>{
      if(playback.current!==utterance)return;
      playback.current=null;
      if(playbackTimer.current!==null)window.clearTimeout(playbackTimer.current);
      playbackTimer.current=null;
      setSpeaking(false);
      if(delayed)speech.cancel();
      const current=sessionRef.current;
      if(current?.status!=='ACTIVE'||blockedReasonRef.current||current.question_generation_status!=='READY'
          ||current.turns.at(-1)?.id!==turn.id||busyRef.current)return;
      setPlaybackDelayed(delayed);
      if(!codingQuestion)startListening(true);
    };
    // Some local voices never fire onstart, onend or onerror after a long editor session.
    playbackTimer.current=window.setTimeout(()=>done(true),3000);
    utterance.onstart=()=>{
      if(playback.current!==utterance)return;
      if(playbackTimer.current!==null)window.clearTimeout(playbackTimer.current);
      setSpeaking(true);
      const maxMs=Math.min(90000,5000+turn.content.split(/\s+/).length*650);
      playbackTimer.current=window.setTimeout(()=>done(true),maxMs);
    };
    utterance.onend=()=>done(false);
    utterance.onerror=()=>done(true);
    try {
      if(speech.paused)speech.resume();
      speech.speak(utterance);
    } catch {done(true);}
  }

  async function saveAnswer(contentOverride?:string) {
    const content=(contentOverride??(codingQuestion?codeDraft.current:draft)).trim();
    const current=sessionRef.current;
    if(!current||current.status!=='ACTIVE'||!content||busyRef.current)return;
    clearAnswerTimer();
    stopListening();
    cancelPlayback();
    busyRef.current=true;setBusy(true);setError('');setNotice('');
    if(!pendingTurnId.current)pendingTurnId.current=newId();
    try {
      if(monitoringQueue.current.length)await flushMonitoring();
      const result=await request('/turns',{method:'POST',body:JSON.stringify({clientTurnId:pendingTurnId.current,content})}) as Invitation;
      const updated=result.session as Session;
      sessionRef.current=updated;setInvitation(result);setSession(updated);
      updateDraft('');setLiveTranscript('');setCodeDraft('');pendingTurnId.current='';
      if(updated.status==='COMPLETED') {
        monitoringAllowedRef.current=false;
        monitoringQueue.current=[];
        setNotice('The interview is complete and has been submitted for recruiter review.');
        cameraStreamRef.current?.getTracks().forEach(track=>track.stop());
        setCameraStream(null);
        setDeviceReady(false);
        if(document.fullscreenElement)void document.exitFullscreen();
      } else {
        setNotice('');
      }
    } catch(reason) {
      setError(reason instanceof Error?reason.message:String(reason));
      setNotice('Your response is still here. Select Retry response to send it again.');
      updateDraft(content);
    } finally {busyRef.current=false;setBusy(false);}
  }

  async function completeCode() {
    if(!currentQuestion||generationActive||clarificationBusy||runBusy||!hasCode||!codeTouched||busyRef.current||blockedReason)return;
    cancelPlayback();
    busyRef.current=true;setBusy(true);setSubmissionPending(true);setError('');
    if(!pendingTurnId.current)pendingTurnId.current=newId();
    try {
      void flushMonitoring();
      const result=await request('/code-complete',{method:'POST',body:JSON.stringify({
        turnId:currentQuestion.id,clientTurnId:pendingTurnId.current,sourceCode:codeDraft.current
      })}) as Invitation;
      const updated=result.session as Session;
      sessionRef.current=updated;setInvitation(result);setSession(updated);
      updateDraft('');setCodeDraft('');setCodeTouched(false);pendingTurnId.current='';
      setRun(null);
      setShowHistory(false);
      setClarificationDraft('');
      if(updated.status==='COMPLETED') {
        monitoringAllowedRef.current=false;
        cameraStreamRef.current?.getTracks().forEach(track=>track.stop());
        setCameraStream(null);setDeviceReady(false);
        if(document.fullscreenElement)void document.exitFullscreen();
      }
      setNotice('');
    } catch(reason){
      setError(reason instanceof Error?reason.message:String(reason));
    } finally {
      busyRef.current=false;setBusy(false);setSubmissionPending(false);
    }
  }

  async function askClarification() {
    if(!currentQuestion||generationActive||!clarificationDraft.trim()||clarificationBusy||busyRef.current||blockedReason)return;
    setClarificationBusy(true);setError('');
    try {
      const result=await request('/clarifications',{method:'POST',body:JSON.stringify({
        turnId:currentQuestion.id,clientTurnId:newId(),content:clarificationDraft.trim()
      })}) as Invitation;
      const updated=result.session as Session;
      sessionRef.current=updated;setInvitation(result);setSession(updated);
      setClarificationDraft('');setShowHistory(true);
    } catch(reason){setError(reason instanceof Error?reason.message:String(reason));}
    finally{setClarificationBusy(false);}
  }

  async function retryQuestion() {
    setBusy(true);setError('');
    try {
      const result=await request('/retry-question',{method:'POST'}) as Invitation;
      const updated=result.session as Session;
      sessionRef.current=updated;setInvitation(result);setSession(updated);
    } catch(reason){setError(reason instanceof Error?reason.message:String(reason));}
    finally{setBusy(false);}
  }

  useEffect(()=>{
    if(!joined||!deviceReady||codingQuestion||!draft.trim()||blockedReason||busy||pendingTurnId.current||session?.status!=='ACTIVE')return;
    clearAnswerTimer();
    answerTimer.current=window.setTimeout(()=>void saveAnswer(draft),2500);
    return clearAnswerTimer;
  },[draft,blockedReason,busy,session?.id,session?.status,codingQuestion,joined,deviceReady]);

  async function runCode() {
    if(!currentQuestion||!canRun||busyRef.current)return;
    const source=codeDraft.current;
    setRunBusy(true);setError('');
    try {
      const queued=await request('/code-runs',{method:'POST',body:JSON.stringify({turnId:currentQuestion.id,sourceCode:source})});
      const active=sessionRef.current;
      if(active?.status!=='ACTIVE'||active.turns.some(turn=>turn.turn_type==='CODE_RESPONSE'&&turn.responds_to_turn_id===currentQuestion.id))return;
      testedSource.current=source;
      setStaleRun(codeDraft.current!==source);
      setRun({id:queued.runId,turn_id:currentQuestion.id,state:'QUEUED',verdict:null,actual_output:null,error_output:null});
    } catch(reason){setError(reason instanceof Error?reason.message:String(reason));}
    finally{setRunBusy(false);}
  }

  useEffect(()=>{
    if(!run||run.state==='FINISHED'||run.turn_id!==currentQuestion?.id||session?.status!=='ACTIVE')return;
    return pollUntilDone(async signal=>{
      const result=await request('/code-runs/'+run.id,{signal,cache:'no-store'}) as CodeRun;
      if(signal.aborted)return true;
      if(result.id!==run.id||result.turn_id!==run.turn_id)throw new Error('Unexpected run result.');
      if(result.state!==run.state)setRun(result);
      setError(error=>error===runError?'':error);
      return result.state==='FINISHED';
    },()=>setError(runError),350);
  },[run?.id,run?.state,currentQuestion?.id,session?.status]);

  async function resume() {
    setError('');
    try {
      await enterFullscreen();
      if(!cameraStream?.getVideoTracks().some(track=>track.readyState==='live')) {
        setDeviceReady(false);
        setNotice('Recheck your camera and microphone permissions to continue.');
        return;
      }
      blockedReasonRef.current='';setBlockedReason('');
      if(currentQuestion&&currentQuestion.turn_type!=='CODE'
          &&session?.question_generation_status==='READY'&&lastSpokenQuestion.current===currentQuestion.id)startListening(true);
    } catch(reason){setError(reason instanceof Error?reason.message:String(reason));}
  }

  async function finish() {
    if(!session||session.status!=='ACTIVE'||busyRef.current||clarificationBusy||runBusy)return;
    const warning=codingQuestion?'Finish the entire interview? Your current solution will be discarded. Choose Complete to submit it first.':'Finish this interview now? Only saved responses will be submitted for recruiter review.';
    if(!window.confirm(warning))return;
    setBusy(true);busyRef.current=true;setError('');
    stopListening();cancelPlayback();
    monitoringAllowedRef.current=false;
    try {
      await flushMonitoring();
      const result=await request('/complete',{method:'POST'}) as Invitation;
      const completed=result.session as Session;
      sessionRef.current=completed;setInvitation(result);setSession(completed);
      monitoringAllowedRef.current=false;
      monitoringQueue.current=[];
      setNotice('The interview is complete and has been submitted for recruiter review.');
      cameraStream?.getTracks().forEach(track=>track.stop());
      if(document.fullscreenElement)void document.exitFullscreen();
    } catch(reason){monitoringAllowedRef.current=true;setError(reason instanceof Error?reason.message:String(reason));}
    finally{busyRef.current=false;setBusy(false);}
  }

  if(loading)return <section className="panel empty">Loading your private interview…</section>;
  if(error&&!invitation)return <section className="panel auth-panel" role="alert"><h2>Interview unavailable</h2><p>{error}</p><p>Ask the recruiter who sent the invitation to check its status.</p></section>;
  if(!invitation)return null;
  if(['EXPIRED','REVOKED'].includes(invitation.status))return <section className="panel auth-panel"><h2>Interview invitation unavailable</h2><p>This private interview link has expired or was withdrawn. Contact the recruiter if you need a new invitation.</p></section>;
  if(invitation.status==='COMPLETED'&&(!session||session.status==='COMPLETED'))return <section className="panel interview-finished"><span className="voice-orb" aria-hidden="true"><span>✓</span></span><span className="admin-kicker">INTERVIEW SUBMITTED</span><h2>Thank you, {invitation.candidate_name}</h2><p>Your interview for <strong>{invitation.role_title}</strong> is complete. Your answers have been submitted for recruiter review.</p></section>;

  const needsPreflight=!session||session.status==='ACTIVE'&&(!deviceReady||!joined);
  const generationActive=session?.question_generation_status==='PENDING'||session?.question_generation_status==='GENERATING';
  const responses=session?.turns.filter(turn=>turn.speaker==='CANDIDATE'&&turn.turn_type!=='CLARIFICATION').length||0;
  const runPending=Boolean(run&&run.state!=='FINISHED');
  const afterCode=session?.turns.at(-1)?.turn_type==='CODE_RESPONSE';
  const readyForSpeech=session?.status==='ACTIVE'&&!codingQuestion&&!generationActive&&session.question_generation_status==='READY';
  const canRun=!busy&&!runBusy&&!runPending&&hasCode&&!blockedReason;
  const phase=agentPhase||session?.question_generation_phase;
  const pendingLabel=afterCode?'Solution saved. Preparing the discussion'
    :phase==='AUTHOR'?'Preparing a coding task based on your experience'
    :phase==='REVIEWER'?'Checking the example, output and explanation'
    :phase==='CLARIFICATION'?'Reviewing your clarification'
    :session?.turns.at(-1)?.speaker==='CANDIDATE'?'Considering your response':'Preparing your first question';
  const stateText=blockedReason?'Paused':busy?'Saving':generationActive?'Thinking':listening?'Listening':speaking?'Speaking':codingQuestion?'Coding':'Ready';
  const renderConversation=(turns:Turn[])=>turns.map(turn=>{
    const details=metadataOf(turn);
    return <article className={`voice-turn ${turn.speaker.toLowerCase()}${turn.turn_type==='CLARIFICATION'?' clarification-turn':''}`} key={turn.id}>
      <div><strong>{turn.speaker==='INTERVIEWER'?'Interviewer':turn.turn_type==='CLARIFICATION'?'Your clarification':'You'}</strong><time>{new Date(turn.created_at).toLocaleTimeString()}</time></div>
      {turn.turn_type==='CODE_RESPONSE'?<details className="candidate-saved-code"><summary>Solution submitted</summary><pre className="candidate-transcript-code">{turn.content}</pre></details>
        :<p>{turn.content}</p>}
      {turn.turn_type==='CODE'&&details.coding_task&&<div className="candidate-coding-prompt"><strong>Coding exercise</strong><p>{details.coding_task}</p><span>Language: {details.language_profile}</span></div>}
    </article>;
  });
  return <div ref={interviewRootRef} className={`candidate-ai-interview${codingQuestion&&!needsPreflight?' in-exercise':''}${fullscreen?' is-fullscreen':''}`}>
    {error&&<div className="message" role="alert">{error}</div>}
    {notice&&<div className="message voice-notice" role="status">{notice}</div>}
    {startingInterview&&!session?<section className="panel candidate-interview-main candidate-interview-setup">
      <span className="admin-kicker">INTERVIEW SETUP</span><h2>Setting up your interview</h2>
      <p>Your private interview is starting. The first question is being prepared.</p>
      <div className="candidate-thinking" role="status" aria-label="Preparing your interview"><span/><span/><span/><span/><span/><span/></div>
    </section>:needsPreflight?<section className="panel candidate-interview-start">
      <span className="admin-kicker">PRIVATE INTERVIEW</span>
      <h2>{session?'Prepare to resume':'Hello, '+invitation.candidate_name}</h2>
      <p><strong>{invitation.role_title}</strong> &middot; Complete by {new Date(invitation.expires_at).toLocaleString()}</p>
      <div className="interview-data-notice"><strong>Before you begin</strong><p>Your recruiter reviews your answers and makes the hiring decision. Camera checks run on your device. Your video is never recorded or uploaded.</p></div>
      <label className="voice-disclosure"><input type="checkbox" checked={aiConsent} onChange={event=>setAiConsent(event.target.checked)} disabled={Boolean(session)}/><span>I consent to using my resume and interview responses to prepare questions and a recruiter review.</span></label>
      <label className="voice-disclosure"><input type="checkbox" checked={speechConsent} onChange={event=>setSpeechConsent(event.target.checked)}/><span>I consent to spoken interview responses and the English voice used during this session.</span></label>
      <label className="voice-disclosure"><input type="checkbox" checked={monitoringConsent} onChange={event=>setMonitoringConsent(event.target.checked)} disabled={invitation.monitoring_consented===true}/><span>I consent to limited session monitoring for human review: tab or full-screen interruptions, camera availability, face count and lighting quality. No photos or video are retained. Events expire after 30 days.</span></label>
      <div className="candidate-camera"><video hidden={!cameraStream} ref={videoRef} muted autoPlay playsInline aria-label="Live camera preview"/><span>{deviceReady?'Camera ready':'Camera preview'}</span></div>
      <button className="secondary" disabled={busy||!aiConsent||!speechConsent||!monitoringConsent} onClick={()=>void checkDevices()}>{busy?'Checking devices…':deviceReady?'Check devices again':'Check camera, microphone, and voice'}</button>
      <button className="primary" disabled={busy||!deviceReady||!aiConsent||!speechConsent||!monitoringConsent||invitation.status==='COMPLETED'} onClick={()=>void startOrResume()}>{busy?'Preparing…':session?'Resume interview':'Start interview'}</button>
    </section>:<section className="panel candidate-interview-main">
      <div className={`candidate-interview-overview${codingQuestion?' has-coding':''}`}>
        <div className="candidate-role">
          <span className="admin-kicker">AI INTERVIEW</span>
          <h2>{invitation.role_title}</h2>
        </div>
        <div className="candidate-stats">
          <span>Approximate duration <strong>{session?.estimated_minutes?'~'+session.estimated_minutes+' min':'Estimating…'}</strong></span>
          <span>Responses <strong>{responses}</strong></span>
        </div>
        <span role="status" className="candidate-activity" data-state={stateText}>{stateText}</span>
        <div className="candidate-camera"><video ref={videoRef} muted autoPlay playsInline aria-label="Live camera preview"/></div>
        {session?.status==='ACTIVE'&&<button className="candidate-finish" disabled={busy||runBusy||clarificationBusy} onClick={()=>void finish()}>Finish interview</button>}
        {cameraWarning&&<p className="candidate-camera-warning" role="status">{cameraWarning}</p>}
        {monitoringSyncError&&<p className="candidate-camera-warning" role="status">Session monitoring events are waiting to sync.</p>}
      </div>
      {codingQuestion? <div className="candidate-coding-workspace">
        <section className="candidate-coding-brief" aria-label="Problem and interview context">
          <div className="candidate-brief-tabs" role="group" aria-label="Exercise context">
            <button aria-pressed={!showHistory} onClick={()=>setShowHistory(false)}>Problem</button>
            <button aria-pressed={showHistory} onClick={()=>setShowHistory(true)}>Conversation{generationActive?' …':''}</button>
          </div>
          <div className="candidate-reading" hidden={showHistory}>
            <div className="candidate-coding-prompt"><ProblemText text={questionMetadata.coding_task||currentQuestion?.content||''}/></div>
          </div>
          <div hidden={!showHistory} ref={conversationRef} className="candidate-conversation" aria-live="polite">
            {session?.turns&&renderConversation(session.turns.filter(turn=>turn.id!==currentQuestion?.id))}
            {generationActive&&<div className="candidate-thinking-row" role="status"><span>Considering your clarification</span><div className="candidate-thinking" aria-label="Thinking"><i/><i/><i/><i/><i/><i/></div></div>}
          </div>
          {session?.question_generation_status==='FAILED'&&<div className="candidate-generation-retry" role="alert"><p>Your clarification is saved.</p><button className="secondary" disabled={busy} onClick={()=>void retryQuestion()}>Retry</button></div>}
          <form className="candidate-ask" onSubmit={event=>{event.preventDefault();void askClarification();}}>
            <textarea aria-label="Ask the interviewer for clarification" value={clarificationDraft} onChange={event=>setClarificationDraft(event.target.value)} maxLength={2000} rows={2} placeholder="Ask about the problem…"/>
            <button type="submit" className="secondary candidate-clarification-button" disabled={busy||clarificationBusy||generationActive||!clarificationDraft.trim()||Boolean(blockedReason)}>{clarificationBusy?'Sending…':'Clarification'}</button>
          </form>
        </section>
        <section className="candidate-code-editor-panel" aria-label="Code editor and actions"
          onKeyDown={event=>{if((event.ctrlKey||event.metaKey)&&event.key==='Enter'){event.preventDefault();if(canRun)void runCode();}}}>
          <div className="candidate-code-editor-heading"><strong>{questionMetadata.function_exercise?'Complete solve':'Your solution'}</strong><span>{languageName(questionMetadata.language_profile)}</span>
            <small className="candidate-indent">Spaces: 4</small>
            <button className="candidate-wrap" aria-pressed={wrapCode} onClick={()=>setWrapCode(value=>!value)}>Wrap lines</button>
          </div>
          <Suspense fallback={<div className="candidate-editor-frame" role="status">Loading editor...</div>}><SolutionEditor key={currentQuestion?.id} initial={questionMetadata.starter_code||''} profile={questionMetadata.language_profile}
            wrap={wrapCode} onChange={editCode} locked={busy||Boolean(blockedReason)}/></Suspense>
          {run&&<section className="candidate-code-result" aria-live="polite">
            <strong>{run.state==='FINISHED'?run.verdict:run.state==='QUEUED'?'Queued for testing…':'Running tests…'}</strong>
            {staleRun&&<small>Earlier version</small>}
            {run.actual_output&&<pre>{run.actual_output}</pre>}{run.error_output&&<pre>{run.error_output}</pre>}
          </section>}
          <div className="candidate-code-actions"><small>{codeTouched?'Ctrl + Enter to run':'Edit your solution to enable Complete.'}</small>
            <button className="secondary" aria-keyshortcuts="Control+Enter Meta+Enter" disabled={!canRun} onClick={()=>void runCode()}>{runBusy?'Queueing…':runPending?'Running…':'Run code'}</button>
            <button className="primary" disabled={busy||runBusy||clarificationBusy||generationActive||!codeTouched||!hasCode||Boolean(blockedReason)} onClick={()=>void completeCode()}>{submissionPending?'Saving...':'Complete'}</button>
          </div>
        </section>
      </div>:<div ref={conversationRef} className="candidate-conversation" aria-live="polite">
        {session?.turns&&renderConversation(session.turns)}
        {generationActive&&<div className="candidate-thinking-row" role="status">
          <span>{pendingLabel}{waitingSeconds>=3?' ('+waitingSeconds+'s)':''}</span>
          <div className="candidate-thinking" aria-label="Thinking"><i/><i/><i/><i/><i/><i/></div>
        </div>}
        {session?.question_generation_status==='FAILED'&&<div className="candidate-generation-retry" role="alert"><p>Your conversation is saved, but the interviewer could not prepare the next question.</p><button className="secondary" disabled={busy} onClick={()=>void retryQuestion()}>Retry question</button></div>}
      </div>}
      {session?.status==='ACTIVE'&&!codingQuestion&&<div className="candidate-live-caption" aria-live="polite"><span>{blockedReason?'Paused':generationActive?'Waiting for the interviewer':busy?'Saving your response':listening?'Listening':speaking?'Interviewer speaking':'Ready'}</span>{liveTranscript&&<p>{liveTranscript}</p>}</div>}
      {readyForSpeech&&latestInterviewerTurn?.id===currentQuestion?.id&&questionMetadata.language_choice&&<div className="candidate-speech-actions" role="group" aria-label="Choose your coding language">
        {['python3','java21','cpp20-gcc','c17-gcc'].map(profile=>
          <button key={profile} className="secondary" disabled={busy||!!blockedReason} onClick={()=>void saveAnswer(languageName(profile))}>{languageName(profile)}</button>)}
      </div>}
      {readyForSpeech&&<div className="candidate-speech-actions">
        {playbackDelayed&&<span role="status">Voice playback was interrupted. You can respond to the question above.</span>}
        {latestInterviewerTurn&&!busy&&!blockedReason&&<div className="candidate-audio-tools">
          <button className="secondary" disabled={Boolean(draft.trim())} onClick={()=>speakQuestion(latestInterviewerTurn)}>Replay question</button>
          {!listening&&<button className="primary" onClick={listenToAnswer}>{speaking?'Answer now':'Start microphone'}</button>}
        </div>}
        <p className="candidate-speech-hint">Speak naturally. Your response is sent after a short pause.</p>
        {draft.trim()&&!busy&&<button className="secondary" disabled={Boolean(blockedReason)} onClick={()=>void saveAnswer(draft)}>{pendingTurnId.current?'Retry response':'Send now'}</button>}
      </div>}
      {blockedReason&&session?.status==='ACTIVE'&&<section className="candidate-interview-paused" role="alert"><strong>Interview paused</strong><p>{blockedReason}</p><button className="primary" disabled={busy} onClick={()=>void resume()}>Resume in full screen</button></section>}
      {session?.status==='COMPLETED'&&<p className="message voice-notice" role="status">Your interview has been submitted. The recruiter will review your responses.</p>}
    </section>}
  </div>;
}
