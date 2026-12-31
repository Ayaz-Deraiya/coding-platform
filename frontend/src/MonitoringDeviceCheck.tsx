import { useEffect, useRef, useState } from 'react';
import { analyze, frameQuality } from './faceAnalysis';
import type { ProctoringPolicy } from './proctoringPolicy';

function cameraError(error:unknown):string{
  if(error instanceof DOMException){
    if(error.name==='NotAllowedError'||error.name==='SecurityError')return 'Camera access was blocked. Allow camera access in your browser settings, then try again.';
    if(error.name==='NotFoundError')return 'No camera was found. Connect a camera and try again.';
    if(error.name==='NotReadableError')return 'The camera is busy in another app. Close that app and try again.';
    if(error.name==='AbortError')return 'The camera preview was interrupted. Please retry the camera check.';
  }
  return error instanceof Error?error.message:String(error);
}

async function playPreview(video:HTMLVideoElement,media:MediaStream){
  if(video.srcObject!==media)video.srcObject=media;
  try{await video.play();}
  catch(error){
    if(!(error instanceof DOMException)||error.name!=='AbortError'||video.srcObject!==media||!media.getVideoTracks().some(track=>track.readyState==='live'))throw error;
    await new Promise<void>(resolve=>requestAnimationFrame(()=>resolve()));
    if(video.srcObject===media&&video.paused)await video.play();
  }
  if(video.readyState<2)await new Promise<void>((resolve,reject)=>{
    const timeout=window.setTimeout(()=>{cleanup();reject(new Error('The camera did not provide a video frame. Check the camera and retry.'));},5000);
    const ready=()=>{cleanup();resolve();};
    const cleanup=()=>{window.clearTimeout(timeout);video.removeEventListener('loadeddata',ready);};
    video.addEventListener('loadeddata',ready,{once:true});
    if(video.readyState>=2)ready();
  });
}

export default function MonitoringDeviceCheck({policy,onStart,reconnect=false}:{policy:ProctoringPolicy;onStart:(consent:boolean,stream:MediaStream|null)=>Promise<void>;reconnect?:boolean}){
  const [consent,setConsent]=useState(false),[ready,setReady]=useState(!policy.camera),[busy,setBusy]=useState(false),[notice,setNotice]=useState('');
  const video=useRef<HTMLVideoElement>(null),current=useRef<MediaStream|null>(null),handedOff=useRef(false);
  useEffect(()=>()=>{if(!handedOff.current)current.current?.getTracks().forEach(track=>track.stop());},[]);

  async function check(){
    if(!consent)return;setBusy(true);setReady(false);setNotice('');
    try{
      if(video.current&&video.current.srcObject===current.current)video.current.srcObject=null;
      current.current?.getTracks().forEach(track=>track.stop());
      if(!navigator.mediaDevices?.getUserMedia)throw new Error('Camera access requires HTTPS or localhost.');
      const media=await navigator.mediaDevices.getUserMedia({video:{width:{ideal:640},height:{ideal:480},facingMode:'user'},audio:false});
      current.current=media;
      if(!video.current)throw new Error('The camera preview is unavailable. Please retry.');
      await playPreview(video.current,media);
      await new Promise<void>(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve())));
      const quality=frameQuality(video.current);
      if(policy.facePresence){const result=await analyze(video.current,false);if(result.faces!==1||result.quality<.5)throw new Error('Ensure exactly one face is visible in adequate lighting, then retry.');}
      else if(quality<.3)throw new Error('The camera view is too dark or unclear. Please retry.');
      setReady(true);setNotice('Device check passed. The preview is being processed locally.');
    }catch(error){setNotice(cameraError(error));}finally{setBusy(false);}
  }

  async function start(){
    if(!consent||!ready)return;setBusy(true);setNotice('');
    try{
      if(policy.camera&&!current.current?.getVideoTracks().some(track=>track.readyState==='live')){setReady(false);throw new Error('The camera disconnected. Allow camera access again before starting.');}
      if(policy.fullscreen&&!document.fullscreenElement){if(!document.documentElement.requestFullscreen)throw new Error('Fullscreen is unavailable in this browser.');await document.documentElement.requestFullscreen();}
      handedOff.current=true;await onStart(true,current.current);
    }catch(error){handedOff.current=false;if(document.fullscreenElement)await document.exitFullscreen().catch(()=>{});setNotice(cameraError(error));}finally{setBusy(false);}
  }

  return <div className="assessment-start monitoring-check"><h3>{reconnect?'Reconnect your monitoring session':'Review monitoring policy'}</h3>
    <ul>{policy.camera&&<li>Camera frames are analyzed on your device.</li>}{policy.facePresence&&<li>Single-face visibility and usable camera quality are monitored.</li>}{policy.baseline&&<li>A starting photograph and sustained possible continuity mismatches may be uploaded. Temporary face comparisons stay on this device.</li>}{policy.periodicPhotos&&<li>One photograph is scheduled every {policy.photoInterval} seconds while the attempt is active.</li>}{policy.tabSwitch&&<li>Tab visibility and absence duration are recorded.</li>}{policy.fullscreen&&<li>Fullscreen exits are recorded during the assessment.</li>}</ul>
    <p>Authorized contest reviewers may inspect evidence for {policy.retentionDays} days. Monitoring observations require human review and do not automatically affect marks. Contact the contest maker for assistance or an accommodation.</p>
    <label className="assessment-check"><input type="checkbox" checked={consent} onChange={e=>{setConsent(e.target.checked);if(!e.target.checked){if(video.current)video.current.srcObject=null;current.current?.getTracks().forEach(track=>track.stop());current.current=null;setReady(!policy.camera);}}}/> I have read and consent to the selected monitoring policy.</label>
    {policy.camera&&<><video ref={video} muted playsInline className="monitoring-preview"/><button className="secondary" disabled={!consent||busy} onClick={()=>void check()}>Allow camera & check</button></>}
    {notice&&<div className="message" role="status">{notice}</div>}
    <button className="primary" disabled={!consent||!ready||busy} onClick={()=>void start()}>{reconnect?'Reconnect assessment':'Start assessment'}</button>
  </div>;
}
