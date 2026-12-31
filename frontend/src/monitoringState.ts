import type { ProctoringPolicy } from './proctoringPolicy';

export type CameraMetrics={availableMs:number;singleFaceMs:number;usableMs:number;monitoredMs:number;unmonitoredMs:number;faceAbsenceMs:number;faceAbsenceCount:number;mismatchCount:number;multipleFaceCount:number};
type Incident={start:number;confirmed:boolean};
type Observation={available:boolean;analyzed:boolean;quality:number;faces:number;distance?:number};
export type ObservationEvent={type:'FACE_ABSENCE'|'MULTIPLE_FACES'|'FACE_MISMATCH';startedAt:number;endedAt:number;confidence?:number;imageQuality?:number;capture?:boolean};
function empty():CameraMetrics{return {availableMs:0,singleFaceMs:0,usableMs:0,monitoredMs:0,unmonitoredMs:0,faceAbsenceMs:0,faceAbsenceCount:0,mismatchCount:0,multipleFaceCount:0};}

export class CameraObservations {
  metrics=empty();
  private absence:Incident|null=null;
  private multiple:Incident|null=null;
  private mismatch:Incident|null=null;
  private lastEvidence=0;

  reset(){this.metrics=empty();this.absence=null;this.multiple=null;this.mismatch=null;}
  observe(now:number,elapsedMs:number,sample:Observation,policy:ProctoringPolicy){
    const metrics=this.metrics,elapsed=Math.max(0,Math.round(elapsedMs)),delta=Math.min(elapsed,policy.samplingSeconds*2000);
    metrics.unmonitoredMs+=elapsed-delta;
    if(sample.available)metrics.availableMs+=delta;
    if(sample.available&&sample.analyzed){metrics.monitoredMs+=delta;if(sample.quality>=.5)metrics.usableMs+=delta;if(policy.facePresence&&sample.faces===1&&sample.quality>=.5)metrics.singleFaceMs+=delta;}
    else metrics.unmonitoredMs+=delta;
    const events:ObservationEvent[]=[],warnings:string[]=[];
    const reliable=sample.available&&sample.analyzed&&sample.quality>=.5&&policy.facePresence;
    if(!reliable){events.push(...this.end(now));return {events,warnings};}
    if(sample.faces===0){
      this.absence??={start:now,confirmed:false};
      if(!this.absence.confirmed&&now-this.absence.start>=policy.graceSeconds*1000){this.absence.confirmed=true;metrics.faceAbsenceCount++;warnings.push('Face not visible. Please return to the camera.');}
      if(this.absence.confirmed)metrics.faceAbsenceMs+=delta;
    }else if(this.absence){if(this.absence.confirmed)events.push({type:'FACE_ABSENCE',startedAt:this.absence.start,endedAt:now,imageQuality:sample.quality});this.absence=null;}
    if(sample.faces>1){
      this.multiple??={start:now,confirmed:false};
      if(!this.multiple.confirmed&&now-this.multiple.start>=policy.graceSeconds*1000){this.multiple.confirmed=true;metrics.multipleFaceCount++;warnings.push('Multiple faces detected.');}
    }else if(this.multiple){if(this.multiple.confirmed)events.push({type:'MULTIPLE_FACES',startedAt:this.multiple.start,endedAt:now,imageQuality:sample.quality});this.multiple=null;}
    if(policy.baseline&&sample.faces===1&&sample.distance!==undefined&&sample.distance>policy.continuityThreshold){
      this.mismatch??={start:now,confirmed:false};
      if(!this.mismatch.confirmed&&now-this.mismatch.start>=policy.graceSeconds*1000){
        this.mismatch.confirmed=true;metrics.mismatchCount++;warnings.push('Possible camera continuity mismatch. This event requires manual review.');
        const capture=now-this.lastEvidence>=policy.incidentCooldownSeconds*1000;
        if(capture)this.lastEvidence=now;
        events.push({type:'FACE_MISMATCH',startedAt:this.mismatch.start,endedAt:now,confidence:Math.min(1,sample.distance),imageQuality:sample.quality,capture});
      }
    }else this.mismatch=null;
    return {events,warnings};
  }

  end(now:number){
    const events:ObservationEvent[]=[];
    if(this.absence?.confirmed)events.push({type:'FACE_ABSENCE',startedAt:this.absence.start,endedAt:now});
    if(this.multiple?.confirmed)events.push({type:'MULTIPLE_FACES',startedAt:this.multiple.start,endedAt:now});
    this.absence=null;this.multiple=null;this.mismatch=null;return events;
  }

  score(policy:ProctoringPolicy):number|null{
    const m=this.metrics,total=m.monitoredMs+m.unmonitoredMs;
    if(!policy.camera||!policy.facePresence||m.monitoredMs<10000||total<=0)return null;
    return Math.round((policy.availabilityWeight*m.availableMs+policy.singleFaceWeight*m.singleFaceMs+policy.usableWeight*m.usableMs)/total);
  }
}

export class TabAbsence {
  private start:number|null=null;
  hide(now:number){if(this.start!==null)return false;this.start=now;return true;}
  show(now:number){if(this.start===null)return null;const result={startedAt:this.start,endedAt:now};this.start=null;return result;}
}

export function nextScheduledPhoto(start:number,now:number,seconds:number){const interval=seconds*1000;return start+(Math.floor(Math.max(0,now-start)/interval)+1)*interval;}
