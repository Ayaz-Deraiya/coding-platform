// Runtime validation coverage for consent, on-device prechecks, and hands-free answers.
// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import CandidateAiInterview,{preferredVoice} from './CandidateAiInterview';

class MockRecognition {
  static instances:MockRecognition[]=[];
  static available=vi.fn(async()=> 'available');
  processLocally=false;
  continuous=false;
  interimResults=false;
  lang='';
  onresult:((event:unknown)=>void)|null=null;
  onerror:((event:{error:string})=>void)|null=null;
  onend:(()=>void)|null=null;
  constructor(){MockRecognition.instances.push(this);}
  start=vi.fn();
  stop=vi.fn(()=>this.onend?.());
  abort=vi.fn();
}

class MockUtterance {
  lang='';
  voice:SpeechSynthesisVoice|null=null;
  rate=1;
  onstart:(()=>void)|null=null;
  onend:(()=>void)|null=null;
  onerror:((event:{error:string})=>void)|null=null;
  constructor(readonly text:string){}
}

describe('candidate AI interview', () => {
  let root: ReturnType<typeof createRoot> | undefined;
  let container: HTMLDivElement | undefined;
  let mediaDescriptor:PropertyDescriptor|undefined;
  let fullscreenDescriptor:PropertyDescriptor|undefined;
  let exitFullscreenDescriptor:PropertyDescriptor|undefined;

  beforeEach(() => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    vi.stubGlobal('SpeechRecognition',MockRecognition);
    vi.stubGlobal('SpeechSynthesisUtterance',MockUtterance);
    vi.stubGlobal('speechSynthesis',{
      getVoices:()=>[{localService:true,lang:'en-US',voiceURI:'local-us',name:'Local US'}],
      cancel:vi.fn(),
      speak:(utterance:MockUtterance)=>{utterance.onstart?.();utterance.onend?.();},
    });
    MockRecognition.instances=[];
    mediaDescriptor=Object.getOwnPropertyDescriptor(navigator,'mediaDevices');
    const track={
      readyState:'live',
      addEventListener:vi.fn(),
      removeEventListener:vi.fn(),
      stop:vi.fn(),
    };
    const audioTrack={...track,readyState:'live'};
    Object.defineProperty(navigator,'mediaDevices',{configurable:true,value:{
      getUserMedia:vi.fn(async()=>({
        getVideoTracks:()=>[track],
        getAudioTracks:()=>[audioTrack],
        getTracks:()=>[track,audioTrack],
      })),
    }});
    fullscreenDescriptor=Object.getOwnPropertyDescriptor(HTMLElement.prototype,'requestFullscreen');
    exitFullscreenDescriptor=Object.getOwnPropertyDescriptor(document,'exitFullscreen');
    Object.defineProperty(HTMLElement.prototype,'requestFullscreen',{configurable:true,value:async function(this:HTMLElement) {
      Object.defineProperty(document,'fullscreenElement',{configurable:true,value:this});
      document.dispatchEvent(new Event('fullscreenchange'));
    }});
    Object.defineProperty(document,'exitFullscreen',{configurable:true,value:vi.fn(async()=>{})});
    vi.spyOn(HTMLMediaElement.prototype,'play').mockResolvedValue();
  });

  afterEach(() => {
    if (root) act(() => root?.unmount());
    root = undefined;
    container?.remove();
    container = undefined;
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    vi.useRealTimers();
    if(mediaDescriptor)Object.defineProperty(navigator,'mediaDevices',mediaDescriptor);
    else Reflect.deleteProperty(navigator,'mediaDevices');
    if(fullscreenDescriptor)Object.defineProperty(HTMLElement.prototype,'requestFullscreen',fullscreenDescriptor);
    else Reflect.deleteProperty(HTMLElement.prototype,'requestFullscreen');
    if(exitFullscreenDescriptor)Object.defineProperty(document,'exitFullscreen',exitFullscreenDescriptor);
    else Reflect.deleteProperty(document,'exitFullscreen');
    Reflect.deleteProperty(document,'fullscreenElement');
  });

  it('prefers an installed female English voice and keeps the local fallback',()=>{
    const male={name:'Microsoft David',lang:'en-US',localService:true} as SpeechSynthesisVoice;
    const female={name:'Microsoft Zira',lang:'en-US',localService:true} as SpeechSynthesisVoice;
    expect(preferredVoice([male,female])).toBe(female);
    expect(preferredVoice([male,{...female,localService:false}])).toBe(male);
  });

  it('requires separate consent and device checks before entering full-screen interview', async () => {
    const expiresAt = new Date(Date.now() + 15 * 60_000).toISOString();
    const api = vi.fn(async (path: string, options?:RequestInit) => {
      if (path === '/interviews/invitations') {
        return {
          candidate_name:'Riya',role_title:'Platform Engineer',status:'PENDING',
          duration_seconds:900,expires_at:expiresAt,monitoring_consented:false,session:{},
        };
      }
      if (path === '/interviews/invitations/start') {
        return {
          candidate_name:'Riya',role_title:'Platform Engineer',status:'ACTIVE',
          duration_seconds:900,expires_at:expiresAt,monitoring_consented:true,
          session:{
            id:'session-1',status:'ACTIVE',duration_seconds:900,estimated_minutes:25,
            started_at:new Date().toISOString(),expires_at:expiresAt,completed_at:null,
            question_generation_status:'READY',question_generation_error:null,
            turns:[{
              id:'question-1',client_turn_id:'turn-1',speaker:'INTERVIEWER',
              turn_type:'CODE',
              content:'You mentioned working with arrays. Let’s work through a related coding problem.',
              metadata_json:JSON.stringify({
                coding_task:'Given an integer array and a target, return the indices of two values that sum to the target.',
                language_profile:'cpp20-gcc',
                starter_code:'',
              }),
              created_at:new Date().toISOString(),
            }],
          },
        };
      }
      throw new Error(`Unexpected request: ${path}`);
    });

    container=document.createElement('div');
    document.body.append(container);
    root=createRoot(container);
    await act(async()=>{
      root?.render(<CandidateAiInterview api={api} token="private-invitation-token"/>);
      await new Promise(resolve=>window.setTimeout(resolve,0));
    });

    const consents=container.querySelectorAll<HTMLInputElement>('input[type="checkbox"]');
    const checkButton=[...container.querySelectorAll('button')].find(button=>button.textContent?.includes('Check camera'));
    const startButton=[...container.querySelectorAll('button')].find(button=>button.textContent==='Start interview');
    expect(consents).toHaveLength(3);
    expect(startButton?.disabled).toBe(true);
    expect(checkButton?.disabled).toBe(true);
    expect(api).toHaveBeenCalledTimes(1);

    await act(async()=>{
      consents.forEach(consent=>consent.click());
    });
    expect(checkButton?.disabled).toBe(false);

    await act(async()=>{
      checkButton?.click();
      await new Promise(resolve=>window.setTimeout(resolve,0));
    });
    const readyStartButton=[...container.querySelectorAll('button')].find(button=>button.textContent==='Start interview');
    expect(readyStartButton?.disabled).toBe(false);
    expect(container.querySelector('select')).toBeNull();
    const selectedStartButton=[...container.querySelectorAll('button')].find(button=>button.textContent==='Start interview');
    expect(selectedStartButton?.disabled).toBe(false);

    await act(async()=>{
      selectedStartButton?.click();
      await new Promise(resolve=>window.setTimeout(resolve,0));
    });
    expect(api).toHaveBeenCalledTimes(2);
    expect(api.mock.calls[1]?.[0]).toBe('/interviews/invitations/start');
    expect(JSON.parse(String(api.mock.calls[1]?.[1]?.body))).toEqual({
      consent:true,monitoringConsent:true,
    });
    expect(container.textContent).not.toContain('You mentioned working with arrays.');
    expect(container.querySelectorAll('.candidate-coding-prompt')).toHaveLength(1);
    expect(container.textContent).toContain('Given an integer array and a target');
    expect(container.textContent).toContain('Approximate duration');
    await act(async()=>{await import('./InterviewEditor');});
    expect(container.querySelector('.cm-editor')).not.toBeNull();
    expect([...container.querySelectorAll('button')].some(button=>button.textContent==='Complete')).toBe(true);
  });

  it('enters the interview immediately while its first question is still generating', async () => {
    const expiresAt=new Date(Date.now()+15*60_000).toISOString();
    const api=vi.fn(async(path:string)=>{
      if(path==='/interviews/invitations')return {
        candidate_name:'Riya',role_title:'Platform Engineer',status:'PENDING',duration_seconds:900,
        expires_at:expiresAt,monitoring_consented:false,session:{},
      };
      if(path==='/interviews/invitations/start')return {
        candidate_name:'Riya',role_title:'Platform Engineer',status:'ACTIVE',duration_seconds:900,
        expires_at:expiresAt,monitoring_consented:true,
        session:{id:'session-async',status:'ACTIVE',duration_seconds:900,estimated_minutes:null,
          started_at:new Date().toISOString(),expires_at:expiresAt,completed_at:null,turns:[],
          question_generation_status:'GENERATING',question_generation_error:null},
      };
      if(path==='/interviews/invitations/progress')return {pending:true};
      throw new Error(`Unexpected request: ${path}`);
    });
    container=document.createElement('div');
    document.body.append(container);
    root=createRoot(container);
    await act(async()=>{
      root?.render(<CandidateAiInterview api={api} token="private-invitation-token"/>);
      await new Promise(resolve=>window.setTimeout(resolve,0));
    });
    const consents=container.querySelectorAll<HTMLInputElement>('input[type="checkbox"]');
    await act(async()=>consents.forEach(consent=>consent.click()));
    const checkButton=[...container.querySelectorAll('button')].find(button=>button.textContent?.includes('Check camera'));
    await act(async()=>{checkButton?.click();await new Promise(resolve=>window.setTimeout(resolve,0));});
    const startButton=[...container.querySelectorAll('button')].find(button=>button.textContent==='Start interview');
    vi.useFakeTimers();
    await act(async()=>{startButton?.click();await vi.advanceTimersByTimeAsync(0);});

    expect(container.textContent).toContain('Preparing your first question');
    expect(container.querySelectorAll('.candidate-thinking i')).toHaveLength(6);
    expect(container.querySelector('.candidate-interview-setup')).toBeNull();
    await act(async()=>{await vi.advanceTimersByTimeAsync(450);});
    expect(api.mock.calls.filter(call=>call[0]==='/interviews/invitations/progress')).toHaveLength(1);
    expect(api.mock.calls.filter(call=>call[0]==='/interviews/invitations')).toHaveLength(1);
    expect(container.textContent).toContain('Preparing your first question');

  });

  it('keeps the active coding workspace open while a clarification is answered', async () => {
    const expiresAt=new Date(Date.now()+15*60_000).toISOString();
    const question={
      id:'code-question',client_turn_id:'question-turn',speaker:'INTERVIEWER' as const,turn_type:'CODE' as const,
      content:'Let’s solve a related coding problem.',created_at:new Date().toISOString(),
      metadata_json:JSON.stringify({coding_task:'Read n integers and print their sum.',language_profile:'cpp20-gcc'}),
    };
    const api=vi.fn(async(path:string)=>{
      if(path==='/interviews/invitations')return {
        candidate_name:'Riya',role_title:'Platform Engineer',status:'PENDING',duration_seconds:900,
        expires_at:expiresAt,monitoring_consented:false,session:{},
      };
      if(path==='/interviews/invitations/start')return {
        candidate_name:'Riya',role_title:'Platform Engineer',status:'ACTIVE',duration_seconds:900,
        expires_at:expiresAt,monitoring_consented:true,
        session:{id:'session-code',status:'ACTIVE',duration_seconds:900,estimated_minutes:25,
          started_at:new Date().toISOString(),expires_at:expiresAt,completed_at:null,
          question_generation_status:'READY',question_generation_error:null,turns:[question]},
      };
      if(path==='/interviews/invitations/clarifications')return {
        candidate_name:'Riya',role_title:'Platform Engineer',status:'ACTIVE',duration_seconds:900,
        expires_at:expiresAt,monitoring_consented:true,
        session:{id:'session-code',status:'ACTIVE',duration_seconds:900,estimated_minutes:25,
          started_at:new Date().toISOString(),expires_at:expiresAt,completed_at:null,
          question_generation_status:'GENERATING',question_generation_error:null,
          turns:[question,{id:'clarification',client_turn_id:'clarification-id',speaker:'CANDIDATE',
            turn_type:'CLARIFICATION',responds_to_turn_id:'code-question',
            content:'What should the input format be?',created_at:new Date().toISOString()}]},
      };
      throw new Error(`Unexpected request: ${path}`);
    });
    container=document.createElement('div');
    document.body.append(container);
    root=createRoot(container);
    await act(async()=>{
      root?.render(<CandidateAiInterview api={api} token="private-invitation-token"/>);
      await new Promise(resolve=>window.setTimeout(resolve,0));
    });
    await act(async()=>container?.querySelectorAll<HTMLInputElement>('input[type="checkbox"]').forEach(item=>item.click()));
    const checkButton=[...container.querySelectorAll('button')].find(button=>button.textContent?.includes('Check camera'));
    await act(async()=>{checkButton?.click();await new Promise(resolve=>window.setTimeout(resolve,0));});
    const startButton=[...container.querySelectorAll('button')].find(button=>button.textContent==='Start interview');
    await act(async()=>{startButton?.click();await new Promise(resolve=>window.setTimeout(resolve,0));});

    const clarification=container.querySelector('textarea');
    await act(async()=>{
      const setter=Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value')?.set;
      setter?.call(clarification,'What should the input format be?');
      clarification?.dispatchEvent(new Event('input',{bubbles:true}));
    });
    const clarificationButton=[...container.querySelectorAll('button')].find(button=>button.textContent==='Clarification');
    await act(async()=>{clarificationButton?.click();await new Promise(resolve=>window.setTimeout(resolve,0));});

    expect(api.mock.calls.some(call=>call[0]==='/interviews/invitations/clarifications')).toBe(true);
    expect(container.querySelector('.candidate-coding-workspace')).not.toBeNull();
    expect(container.querySelector('[aria-label="Problem and interview context"]')).not.toBeNull();
    expect(container.querySelector('[aria-label="Code editor and actions"]')).not.toBeNull();
    await act(async()=>{await import('./InterviewEditor');});
    expect(container.querySelector('.cm-editor')).not.toBeNull();
    expect(container.textContent).toContain('Your clarification');
    expect([...container.querySelectorAll('button')].some(button=>button.textContent==='Complete')).toBe(true);
  });

  it('submits a spoken answer automatically after a short pause', async () => {
    vi.useFakeTimers();
    const expiresAt=new Date(Date.now()+15*60_000).toISOString();
    const turns=[{
      id:'question-1',client_turn_id:'question-turn',speaker:'INTERVIEWER' as const,
      content:'How do you handle a dependency outage?',created_at:new Date().toISOString(),
    }];
    const api=vi.fn(async(path:string)=>{
      if(path==='/interviews/invitations')return {
        candidate_name:'Riya',role_title:'Platform Engineer',status:'PENDING',duration_seconds:900,
        expires_at:expiresAt,monitoring_consented:false,session:{},
      };
      if(path==='/interviews/invitations/start')return {
        candidate_name:'Riya',role_title:'Platform Engineer',status:'ACTIVE',duration_seconds:900,
        expires_at:expiresAt,monitoring_consented:true,
        session:{id:'session-1',status:'ACTIVE',duration_seconds:900,estimated_minutes:25,
          started_at:new Date().toISOString(),expires_at:expiresAt,completed_at:null,
          question_generation_status:'READY',question_generation_error:null,turns},
      };
      if(path==='/interviews/invitations/turns')return {
        candidate_name:'Riya',role_title:'Platform Engineer',status:'ACTIVE',duration_seconds:900,
        expires_at:expiresAt,monitoring_consented:true,
        session:{id:'session-1',status:'ACTIVE',duration_seconds:900,estimated_minutes:25,
          started_at:new Date().toISOString(),expires_at:expiresAt,completed_at:null,
          question_generation_status:'PENDING',question_generation_error:null,
          turns:[...turns,{id:'answer-1',client_turn_id:'answer-id',speaker:'CANDIDATE',
            content:'I use timeouts and bounded retries.',created_at:new Date().toISOString()},
          {id:'question-2',client_turn_id:'next-turn',speaker:'INTERVIEWER',
            content:'How would you prevent a retry storm?',created_at:new Date().toISOString()}]},
      };
      throw new Error(`Unexpected request: ${path}`);
    });

    container=document.createElement('div');
    document.body.append(container);
    root=createRoot(container);
    await act(async()=>{
      root?.render(<CandidateAiInterview api={api} token="private-invitation-token"/>);
      await vi.advanceTimersByTimeAsync(0);
    });
    const consents=container.querySelectorAll<HTMLInputElement>('input[type="checkbox"]');
    await act(async()=>consents.forEach(consent=>consent.click()));
    const checkButton=[...container.querySelectorAll('button')].find(button=>button.textContent?.includes('Check camera'));
    await act(async()=>{checkButton?.click();await vi.advanceTimersByTimeAsync(0);});
    const startButton=[...container.querySelectorAll('button')].find(button=>button.textContent==='Start interview');
    await act(async()=>{startButton?.click();await vi.advanceTimersByTimeAsync(0);});

    const recognizer=MockRecognition.instances.find(instance=>instance.start.mock.calls.length>0);
    expect(recognizer).toBeDefined();
    await act(async()=>{
      recognizer?.onresult?.({
        resultIndex:0,
        results:[{0:{transcript:'I use timeouts and bounded retries.'},isFinal:true,length:1}],
      });
    });
    expect(container.textContent).toContain('I use timeouts and bounded retries.');
    await act(async()=>{await vi.advanceTimersByTimeAsync(2499);});
    expect(api.mock.calls.some(call=>call[0]==='/interviews/invitations/turns')).toBe(false);
    await act(async()=>{await vi.advanceTimersByTimeAsync(1);});
    expect(api.mock.calls.some(call=>call[0]==='/interviews/invitations/turns')).toBe(true);
    expect(container.textContent).toContain('How would you prevent a retry storm?');
    expect(container.querySelector('textarea')).toBeNull();
  });
});
