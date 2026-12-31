import { useEffect, useRef, useState } from 'react';
import { analyze, continuityDistance, frameQuality, photograph } from './faceAnalysis';
import type { ProctoringPolicy } from './proctoringPolicy';
import { CameraObservations, TabAbsence, nextScheduledPhoto } from './monitoringState';

type Api=(path:string,options?:RequestInit)=>Promise<any>;
type Session={sessionId:string;key:string;expiresAt:string;initialPhotoTaken:boolean};
type Event={id:string;sequence:number;type:string;startedAt:number;endedAt:number;confidence?:number;imageQuality?:number;reason?:string};
type Pending={payload:string;signature:string;count:number;eventIds:string[]};
const base64Url=(bytes:Uint8Array)=>btoa(String.fromCharCode(...bytes)).replaceAll('+','-').replaceAll('/','_').replace(/=+$/,'');
const decodeKey=(key:string)=>Uint8Array.from(atob(key.replaceAll('-','+').replaceAll('_','/').padEnd(Math.ceil(key.length/4)*4,'=')),char=>char.charCodeAt(0));

export default function ProctoringMonitor({api,contestId,policy,stream:startingStream,active,registerFlush}:{api:Api;contestId:string;policy:ProctoringPolicy;stream:MediaStream|null;active:boolean;registerFlush:(flush:()=>Promise<boolean>)=>void}){
  const [stream,setStream]=useState(startingStream),[status,setStatus]=useState('Connecting monitoring'),[warning,setWarning]=useState(''),[score,setScore]=useState<number|null>(null),[collapsed,setCollapsed]=useState(true),[ready,setReady]=useState(false);
  const video=useRef<HTMLVideoElement>(null),session=useRef<Session|null>(null),key=useRef<CryptoKey|null>(null),currentStream=useRef<MediaStream|null>(startingStream);
  const events=useRef<Event[]>([]),images=useRef<Map<string,Blob>>(new Map()),sequence=useRef(0),observations=useRef(new CameraObservations()),pending=useRef<Pending|null>(null),sending=useRef<Promise<boolean>|null>(null);
  const baseline=useRef<Float32Array|null>(null),baselineUnavailable=useRef(false),initialCaptured=useRef(false),activeRef=useRef(active),warningCount=useRef(0);
  const hidden=useRef(new TabAbsence()),blurred=useRef<number|null>(null),offline=useRef<number|null>(null);
  activeRef.current=active;

  function add(type:string,startedAt=Date.now(),endedAt=startedAt,extra:Partial<Event>={},photo?:Blob|null){
    if(!activeRef.current||!session.current)return;
    const event:Event={id:crypto.randomUUID(),sequence:++sequence.current,type,startedAt,endedAt,...extra};
    if(events.current.length>=250){const removed=events.current.shift();if(removed)images.current.delete(removed.id);}
    events.current.push(event);if(photo)images.current.set(event.id,photo);
  }
  function warn(message:string){warningCount.current++;setWarning(warningCount.current>=policy.warningThreshold?`${message} Review threshold reached.`:message);}
  async function openSession(){
    const value:Session=await api('/proctoring/sessions',{method:'POST',body:JSON.stringify({contestId})});
    const imported=await crypto.subtle.importKey('raw',decodeKey(value.key),{name:'HMAC',hash:'SHA-256'},false,['sign']);
    session.current=value;key.current=imported;events.current=[];images.current.clear();sequence.current=0;observations.current.reset();pending.current=null;setReady(true);setStatus('Monitoring connected');
    setWarning('');
    if(value.initialPhotoTaken&&!baseline.current&&policy.baseline&&!baselineUnavailable.current){baselineUnavailable.current=true;add('BASELINE_UNAVAILABLE',Date.now(),Date.now(),{reason:'Temporary reference unavailable after reconnect'});}
    initialCaptured.current=value.initialPhotoTaken;
    if((performance.getEntriesByType('navigation')[0] as PerformanceNavigationTiming|undefined)?.type==='reload')add('PAGE_RELOAD');
  }

  async function flush():Promise<boolean>{
    if(sending.current)return sending.current;
    const current=session.current,signingKey=key.current;
    if(!current||!signingKey||!activeRef.current)return false;
    sending.current=(async()=>{
      try{
        let batch=pending.current;
        if(!batch){const selected=events.current.slice(0,50);const payload=JSON.stringify({batchId:crypto.randomUUID(),events:selected,metrics:{...observations.current.metrics},timestamp:Date.now()});const signature=base64Url(new Uint8Array(await crypto.subtle.sign('HMAC',signingKey,new TextEncoder().encode(payload))));batch={payload,signature,count:selected.length,eventIds:selected.map(event=>event.id)};pending.current=batch;}
        const ack=await api(`/proctoring/sessions/${current.sessionId}/events`,{method:'POST',body:JSON.stringify({payload:batch.payload,signature:batch.signature})});
        setScore(ack.score??null);events.current=events.current.filter(event=>!batch!.eventIds.includes(event.id));pending.current=null;setStatus('Monitoring connected');
        for(const eventId of batch.eventIds){const photo=images.current.get(eventId);if(!photo)continue;images.current.delete(eventId);if(!activeRef.current)break;try{const data=new FormData();data.append('eventId',eventId);data.append('file',photo,'evidence.jpg');await api(`/proctoring/sessions/${current.sessionId}/photos`,{method:'POST',body:data});}catch{add('PHOTO_FAILED',Date.now(),Date.now(),{reason:'Evidence upload failed'});}}
        return true;
      }catch(error){setStatus('Monitoring synchronization interrupted');setWarning(`Monitoring updates could not be saved: ${error instanceof Error?error.message:String(error)}`);return false;}
      finally{sending.current=null;}
    })();return sending.current;
  }
  async function tick(){
    if(!activeRef.current)return;
    const staleBatch=pending.current&&Date.now()-Number(JSON.parse(pending.current.payload).timestamp)>150000;
    if(!session.current||new Date(session.current.expiresAt).getTime()<Date.now()+30000||staleBatch){
      if(session.current)await flush();
      try{await openSession();add('RECONNECTED');}catch(error){setStatus('Monitoring connection unavailable');setWarning(`Could not connect to monitoring: ${error instanceof Error?error.message:String(error)}`);}
      return;
    }
    await flush();
  }
  useEffect(()=>{let stopped=false;void openSession().catch(error=>{if(!stopped){setStatus('Monitoring connection unavailable');setWarning(`Could not connect to monitoring: ${error instanceof Error?error.message:String(error)}`);}});const heartbeat=window.setInterval(()=>void tick(),10000);return()=>{stopped=true;clearInterval(heartbeat);currentStream.current?.getTracks().forEach(track=>track.stop());baseline.current?.fill(0);baseline.current=null;images.current.clear();key.current=null;};},[contestId]);

  useEffect(()=>{
    currentStream.current=stream;
    const preview=video.current;
    if(preview&&stream){
      if(preview.srcObject!==stream)preview.srcObject=stream;
      if(preview.paused)void preview.play().catch(error=>{
        if(currentStream.current!==stream)return;
        setStatus('Camera preview unavailable');
        setWarning(error instanceof DOMException&&error.name==='AbortError'
          ?'The camera preview was interrupted. Reconnect the camera if it does not resume.'
          :'The camera preview could not start. Reconnect the camera and try again.');
      });
    }
    if(!stream)return;
    const ended=()=>{add('CAMERA_INTERRUPTION',Date.now(),Date.now(),{reason:'Camera track ended'});warn('Camera interrupted. Reconnect your camera.');setCollapsed(false);stream.getTracks().forEach(track=>track.stop());setStream(null);};
    const track=stream.getVideoTracks()[0];track?.addEventListener('ended',ended);track?.addEventListener('mute',ended);
    return()=>{track?.removeEventListener('ended',ended);track?.removeEventListener('mute',ended);};
  },[stream]);
  async function reconnectCamera(){try{const media=await navigator.mediaDevices.getUserMedia({video:{width:{ideal:640},height:{ideal:480},facingMode:'user'},audio:false});currentStream.current?.getTracks().forEach(track=>track.stop());setStream(media);setWarning('');add('CAMERA_PERMISSION',Date.now(),Date.now(),{reason:'Camera reconnected'});}catch(error){add('CAMERA_PERMISSION',Date.now(),Date.now(),{reason:'Camera permission denied'});setWarning(`Camera access is unavailable. Check browser permissions and try again${error instanceof Error&&error.message?`: ${error.message}`:'.'}`);}}

  async function retryMonitoring(){
    setStatus('Reconnecting monitoring…');
    if(!session.current||!ready){
      try{await openSession();add('RECONNECTED');}
      catch(error){setStatus('Monitoring connection unavailable');setWarning(`Could not connect to monitoring: ${error instanceof Error?error.message:String(error)}`);}
      return;
    }
    await tick();
  }

  useEffect(()=>{
    if(!ready||!active||!policy.camera)return;
    let stopped=false,timer:number|undefined,last=performance.now(),modelReported=false;
    async function sample(){
      if(stopped||!activeRef.current)return;
      const time=performance.now(),elapsed=Math.max(0,Math.round(time-last));last=time;
      const now=Date.now(),view=video.current,available=!!view&&!!currentStream.current?.getVideoTracks().some(track=>track.readyState==='live'&&!track.muted)&&view.readyState>=2;
      let result:{quality:number;faces:number;descriptor?:Float32Array}={quality:0,faces:0};
      let analyzed=false,distance:number|undefined;
      if(available&&view)try{
        result=policy.facePresence?await analyze(view,policy.baseline):{quality:frameQuality(view),faces:0};analyzed=true;
        if(stopped||!activeRef.current)return;
        if(policy.baseline&&result.descriptor&&result.faces===1&&result.quality>=.5){
          if(!baseline.current&&!baselineUnavailable.current&&!initialCaptured.current){baseline.current=result.descriptor;initialCaptured.current=true;const image=await photograph(view);add('INITIAL_PHOTO',now,now,{imageQuality:result.quality,...(!image?{reason:'Photograph unavailable'}:{})},image);}
          else if(baseline.current){distance=continuityDistance(baseline.current,result.descriptor);result.descriptor.fill(0);}
        }
      }catch{if(!modelReported){modelReported=true;add('MONITORING_UNAVAILABLE',now,now,{reason:'Local face analysis unavailable'});warn('Camera analysis is unavailable; monitoring is inconclusive.');}}
      const observation=observations.current.observe(now,elapsed,{available,analyzed,quality:result.quality,faces:result.faces,distance},policy);
      for(const warning of observation.warnings)warn(warning);
      for(const event of observation.events){const {type,startedAt,endedAt,confidence,imageQuality,capture}=event;const image=capture&&view?await photograph(view):null;add(type,startedAt,endedAt,{confidence,imageQuality,...(type==='FACE_MISMATCH'?{reason:capture?(image?'Descriptor distance exceeded the threshold':'Photograph unavailable'):'Incident photograph cooldown'}:{})},image);}
      setScore(observations.current.score(policy));
      if(!stopped)timer=window.setTimeout(()=>void sample(),policy.samplingSeconds*1000);
    }
    timer=window.setTimeout(()=>void sample(),policy.samplingSeconds*1000);
    return()=>{stopped=true;if(timer!==undefined)clearTimeout(timer);};
  },[ready,active,policy.camera,policy.facePresence,policy.baseline]);

  useEffect(()=>{
    if(!ready||!active||!policy.periodicPhotos)return;
    const start=Date.now();let timer:number;
    function schedule(){timer=window.setTimeout(()=>{if(activeRef.current){const at=Date.now();void (async()=>{const image=video.current?await photograph(video.current):null;if(image)add('SCHEDULED_PHOTO',at,at,{},image);else add('PHOTO_FAILED',at,at,{reason:'Scheduled photo unavailable'});})();schedule();}},Math.max(1,nextScheduledPhoto(start,Date.now(),policy.photoInterval)-Date.now()));}
    schedule();return()=>clearTimeout(timer);

  },[ready,active,policy.periodicPhotos,policy.photoInterval]);

  useEffect(()=>{
    if(!ready||!active)return;
    const visibility=()=>{if(!policy.tabSwitch)return;if(document.hidden){if(hidden.current.hide(Date.now()))warn('Assessment tab is hidden.');}else{const incident=hidden.current.show(Date.now());if(incident)add('TAB_HIDDEN',incident.startedAt,incident.endedAt);}};
    const fullscreen=()=>{if(policy.fullscreen&&!document.fullscreenElement){add('FULLSCREEN_EXIT');warn('Fullscreen was exited.');}};
    const blur=()=>{if(blurred.current===null)blurred.current=Date.now();};const focus=()=>{if(blurred.current!==null){add('WINDOW_BLUR',blurred.current,Date.now());blurred.current=null;}};
    const down=()=>{offline.current=Date.now();setStatus('Network disconnected');};const up=()=>{if(offline.current!==null){add('NETWORK_DOWN',offline.current,Date.now());offline.current=null;}add('RECONNECTED');void tick();};
    document.addEventListener('visibilitychange',visibility);document.addEventListener('fullscreenchange',fullscreen);window.addEventListener('blur',blur);window.addEventListener('focus',focus);window.addEventListener('offline',down);window.addEventListener('online',up);
    return()=>{document.removeEventListener('visibilitychange',visibility);document.removeEventListener('fullscreenchange',fullscreen);window.removeEventListener('blur',blur);window.removeEventListener('focus',focus);window.removeEventListener('offline',down);window.removeEventListener('online',up);};
  },[ready,active]);

  useEffect(()=>{registerFlush(async()=>{const now=Date.now(),tab=hidden.current.show(now);if(tab)add('TAB_HIDDEN',tab.startedAt,tab.endedAt);for(const incident of observations.current.end(now))add(incident.type,incident.startedAt,incident.endedAt);return await flush();});},[ready]);
  useEffect(()=>{if(!active){currentStream.current?.getTracks().forEach(track=>track.stop());baseline.current?.fill(0);baseline.current=null;setStream(null);}},[active]);
  if(!active)return null;
  const connectionIssue=!ready||status.includes('interrupted')||status.includes('unavailable');
  const cameraSummary=!stream?'Camera disconnected':!ready?'Camera active · Monitoring connection pending':score===null?'Camera active · Analysis starting':'Camera active · Monitoring active';
  return <aside className="monitoring-indicator"><div className="monitoring-summary"><span className={connectionIssue?'monitoring-state is-warning':'monitoring-state'}>{status}</span>{policy.camera&&<span className="monitoring-camera-state">{cameraSummary}</span>}{connectionIssue&&<button className="secondary monitoring-retry" onClick={()=>void retryMonitoring()}>Retry connection</button>}<button className="secondary monitoring-toggle" onClick={()=>setCollapsed(!collapsed)}>{collapsed?'Show':'Hide'} monitoring</button></div>
    {warning&&<div role="alert" className="monitoring-warning">{warning}</div>}
    <div className={collapsed?'monitoring-content collapsed':'monitoring-content'}>{policy.camera&&<><video ref={video} muted playsInline className="monitoring-preview"/>{!stream&&<button className="secondary" onClick={()=>void reconnectCamera()}>Reconnect camera</button>}</>}{policy.fullscreen&&!document.fullscreenElement&&<button className="secondary" onClick={()=>void document.documentElement.requestFullscreen().catch(error=>setWarning(`Fullscreen unavailable: ${error instanceof Error?error.message:String(error)}`))}>Return to fullscreen</button>}</div>
  </aside>;
}
