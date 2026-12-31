import React, { useEffect, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import SolveWorkspace from './SolveWorkspace';
import AdminPortal from './AdminPortal';
import RepositoryChallenge from './RepositoryChallenge';
import MonitoringDeviceCheck from './MonitoringDeviceCheck';
import ProctoringMonitor from './ProctoringMonitor';
import { enabled as monitoringEnabled, parsePolicy } from './proctoringPolicy';
import CodeMirror from '@uiw/react-codemirror';
import { cpp } from '@codemirror/lang-cpp';
import { java } from '@codemirror/lang-java';
import { python } from '@codemirror/lang-python';
import { oneDark } from '@codemirror/theme-one-dark';
import './style.css';
import './theme.css';
import { PreferencesProvider, usePreferences } from './preferences';
import SettingsPage from './SettingsPage';
import PricingPage from './PricingPage';
import WorkspaceAccessPreview from './WorkspaceAccessPreview';
import VoiceInterviewPage from './VoiceInterviewPage';

const API = (import.meta.env.VITE_API_URL || '/api/v1').replace(/\/+$/, '');
type User = { id: string; handle: string; roles: string[] };
function savedAuth(key: 'accessToken' | 'user'): string | null {
  return localStorage.getItem(key) ?? sessionStorage.getItem(key);
}
type PublicProfile = { handle:string; submissions:number; accepted:number; solved:number };
type SubmissionPage = { items:Submission[]; page:number; total:number; totalPages:number };
type Problem = { id: string; slug: string; statement_md: string; checker_type?: string; position?: number; points?: number; is_optional?:boolean; attempted?:boolean; question_type?: 'CODING'|'MCQ'|'REPOSITORY'; category?: string; difficulty?: string; visibility?: string; mcq_options?: string[]|string; mcq_multiple?: boolean;topic_tags?:string;starter_code?:string;limits_json?:string;repository_name?:string;environment_profile?:string;seeded_bug_count?:number;estimated_minutes?:number;public_test_count?:number;framework_count?:number;ai_enabled?:boolean };
type Contest = { id: string; slug: string; title?:string; status: string; starts_at: string; ends_at: string; format: string; visibility?:string; invitation_id?:string; accepted?:boolean; description?:string; instructions?:string; attempt_duration_seconds?:number; results_released?:boolean; proctoring_policy?:string };
type Attempt = {status:string;attemptId?:string;startedAt?:string;expiresAt?:string};
type Submission = { id: string; problem_id: string; submitted_at: string; state: string; verdict: string | null; language_profile: string; source_code?: string; passed_tests?: number; total_tests?: number; failed_test_case?: number | null };
type Standing = { handle: string; solved: number; points: number; penalty: number };
type Page = 'problems' | 'contests' | 'profile' | 'submission' | 'admin' | 'workspace' | 'interview' | 'login' | 'register' | 'invite' | 'settings' | 'pricing' | 'contact' | 'notfound';
if (location.pathname === '/') history.replaceState({},'', '/problems');
const route = decodeURIComponent(location.pathname);
const adminRoutes=new Set(['/admin','/admin/dashboard','/admin/questions','/admin/contests','/admin/private-contests','/admin/code-debugging','/admin/users','/admin/ai-usage','/admin/subscriptions','/admin/interviews']);
const knownContestRoute=route==='/contest'||route==='/contests'||/^\/contest\/[^/]+(?:\/ranking|\/problems(?:\/(?:coding|mcq|repository))?\/[^/]+)?$/.test(route);
const initialPage:Page = route.startsWith('/user/') ? 'profile' : route.startsWith('/submission_id/') ? 'submission' : knownContestRoute ? 'contests' : adminRoutes.has(route) ? 'admin' : route === '/workspace'||route==='/workspace/interviews' ? 'workspace' : route==='/interview'?'interview' : route === '/login' ? 'login' : route === '/register' ? 'register' : route === '/invite'?'invite':route === '/settings'?'settings':route==='/pricing'?'pricing':route==='/contact'?'contact':route==='/problems'||/^\/problems\/[^/]+$/.test(route)||/^\/problem\/(?:coding|mcq|repository)\/[^/]+$/.test(route)?'problems':'notfound';
const title = (slug:string) => slug.split('-').map(word=>word[0]?.toUpperCase()+word.slice(1)).join(' ');
const displayVerdict = (value?:string|null) => value ? value.toLowerCase().split('_').map(word=>word[0].toUpperCase()+word.slice(1)).join(' ') : 'Judging';
const summary = (statement:string) => statement.replace(/!\[[^\]]*\]\(data:image\/[^)]+\)/g,'').replace(/^(?:\s*#{1,3}[ \t]+[^\r\n]+\r?\n)+/,'').split(/^##\s+/m)[0].replace(/`/g,'').trim();

function App() {
  const [token, setToken] = useState(savedAuth('accessToken') || '');
  const [user, setUser] = useState<User | null>(() => { try { return JSON.parse(savedAuth('user') || 'null'); } catch { return null; } });
  const interviewInvitationToken=route==='/interview'?location.hash.slice(1):'';
  const [page] = useState<Page>(initialPage);
  const [problems, setProblems] = useState<Problem[]>([]);
  const [publicLoading, setPublicLoading] = useState(true);
  const [contests, setContests] = useState<Contest[]>([]);
  const [registrations,setRegistrations] = useState<Record<string,boolean>>({});
  const [problemSection,setProblemSection] = useState<'CODING'|'MCQ'|'REPOSITORY'>(()=>route.startsWith('/problem/repository/')?'REPOSITORY':route.startsWith('/problem/mcq/')?'MCQ':'CODING');
  const [problemQuery,setProblemQuery] = useState('');
  const [problemCategory,setProblemCategory] = useState('ALL');
  const [problemDifficulty,setProblemDifficulty] = useState('ALL');
  const [routePending,setRoutePending] = useState(initialPage!=='notfound'&&(/^\/problems\/|^\/problem\/|^\/contest\//.test(route)));
  const [selected, setSelected] = useState<Problem | null>(null);
  const [contest, setContest] = useState<Contest | null>(null);
  const [attempt,setAttempt] = useState<Attempt>({status:'NOT_STARTED'});
  const [cameraStream,setCameraStream]=useState<MediaStream|null>(null);
  const [inFullscreen,setInFullscreen]=useState(Boolean(document.fullscreenElement));
  const proctorFlush=useRef<(()=>Promise<boolean>)|null>(null);
  const [clock,setClock] = useState(Date.now());
  const [privateResult,setPrivateResult]=useState<{points:number;solved:number;status:string;mcq_results?:{slug:string;explanation:string;is_correct:boolean;marks:number}[]}|null>(null);
  const [myContestStanding,setMyContestStanding]=useState<(Standing&{rank:number})|null>(null);
  const [contestResultMessage,setContestResultMessage]=useState('');
  const [contestProblems, setContestProblems] = useState<Problem[]>([]);
  const [standings, setStandings] = useState<Standing[]>([]);
  const [message, setMessage] = useState('');
  const [loading, setLoading] = useState(false);
  const [credentials, setCredentials] = useState({ handle: '', email: '', password: '' });
  const [verifyMode,setVerifyMode]=useState(false);
  const [verificationCode,setVerificationCode]=useState('');
  const [registrationCodeSent,setRegistrationCodeSent]=useState(false);

  useEffect(()=>{if(page==='login'&&sessionStorage.getItem('registrationComplete')){sessionStorage.removeItem('registrationComplete');setMessage('Account created. Sign in to continue.');}},[page]);

  useEffect(() => {
    if (token) localStorage.setItem('accessToken', token);
    if (user) localStorage.setItem('user', JSON.stringify(user));
    const syncAuth = (event: StorageEvent) => {
      if (event.key === 'accessToken') setToken(event.newValue || '');
      if (event.key === 'user') {
        try { setUser(event.newValue ? JSON.parse(event.newValue) as User : null); }
        catch { setUser(null); }
      }
    };
    window.addEventListener('storage', syncAuth);
    return () => window.removeEventListener('storage', syncAuth);
  }, [token, user]);

  async function api<T = any>(path: string, options: RequestInit = {}): Promise<T> {
    const adminRead=path.startsWith('/problems/admin')||path==='/contests/admin';
    const publicRead = !adminRead && (!options.method || options.method === 'GET') && (/^\/problems(?:\/[^/]+(?:\/[^/]+)?)?$/.test(path) || /^\/contests(?:\/[^/]+(?:\/standings)?)?$/.test(path) || path.startsWith('/users/'));
    const requestHeaders = (activeToken: string) => {
      const headers = new Headers(options.headers);
      if (!(options.body instanceof FormData) && !headers.has('Content-Type')) headers.set('Content-Type', 'application/json');
      if (activeToken && !publicRead) headers.set('Authorization', `Bearer ${activeToken}`);
      return headers;
    };
    let response = await fetch(`${API}${path}`, { ...options, headers: requestHeaders(token) });
    if (response.status === 403 && token && !path.startsWith('/auth/')) {
      const refreshed = await fetch(`${API}/auth/refresh`, { method: 'POST', headers: { Authorization: `Bearer ${token}` } });
      if (refreshed.ok) {
        const session = await refreshed.json();
        localStorage.setItem('accessToken', session.accessToken);
        localStorage.setItem('user', JSON.stringify(session.user));
        setToken(session.accessToken);
        setUser(session.user);
        response = await fetch(`${API}${path}`, { ...options, headers: requestHeaders(session.accessToken) });
      }
    }
    const body = response.status === 204 ? '' : await response.text();
    const contentType=response.headers.get('content-type')||'';
    if(response.ok&&contentType.toLowerCase().includes('text/csv'))return new Blob([body],{type:contentType}) as T;
    let data: unknown = null;
    let invalidJson = false;
    if (body.trim()) {
      try {
        data = JSON.parse(body) as unknown;
      } catch {
        invalidJson = true;
        data = body.trim();
      }
    }
    if (response.status === 401) {
      localStorage.removeItem('accessToken');
      localStorage.removeItem('user');
      sessionStorage.removeItem('accessToken');
      sessionStorage.removeItem('user');
      setToken('');
      setUser(null);
      throw new Error('Your session has expired or is invalid. Sign in again to run or submit code.');
    }
    const errorMessage = typeof data === 'string'
      ? data
      : data && typeof data === 'object' && 'message' in data && typeof data.message === 'string'
        ? data.message
        : data && typeof data === 'object' && 'error' in data && typeof data.error === 'string'
          ? data.error
          : undefined;
    if (!response.ok) throw new Error(errorMessage || `HTTP ${response.status}`);
    if (invalidJson) throw new Error('The server returned an invalid response.');
    return data as T;
  }
  async function loadPublic() {
    try {
      const [coding,mcq,repositories,contestList,invited]=await Promise.all([api('/problems/coding'),api('/problems/mcq'),api('/problems/repository'),api('/contests'),token?api<Contest[]>('/invitations').catch(()=>[]):Promise.resolve([])]);
      setProblems([...(coding as Problem[]),...(mcq as Problem[]),...(repositories as Problem[])]);
      setContests([...contestList,...invited]);
    }
    catch (error) { setMessage(String(error)); }
    finally { setPublicLoading(false); }
  }
  useEffect(() => { void loadPublic(); }, []);
  useEffect(()=>{
    if(page==='invite'&&location.hash.length>1){sessionStorage.setItem('pendingInvitation',location.hash.slice(1));history.replaceState({},'',location.pathname);}
  },[]);
  useEffect(() => {
    if (!token) return;
    void api('/auth/refresh', { method: 'POST' }).then(session => {
      setToken(session.accessToken);
      setUser(session.user);
    }).catch(() => {});
  }, []);
  useEffect(()=>{
    if(!token)return;
    const interval=window.setInterval(()=>{void api('/auth/refresh',{method:'POST'}).then(session=>{setToken(session.accessToken);setUser(session.user);}).catch(()=>{});},300000);
    return()=>clearInterval(interval);
  },[token]);
  useEffect(() => {
    if(!user){setRegistrations({});return;}
    let cancelled=false;
    void Promise.all(contests.map(async value=>{
      try { const result=await api(`/contests/${value.id}/registration`); return [value.id,Boolean(result.registered)] as const; }
      catch { return [value.id,false] as const; }
    })).then(rows=>{if(!cancelled)setRegistrations(Object.fromEntries(rows));});
    return ()=>{cancelled=true;};
  },[contests,user]);
  useEffect(()=>{
    if(!contest||attempt.status!=='ACTIVE'||!user)return;
    const countdown=window.setInterval(()=>setClock(Date.now()),1000);
    const heartbeat=window.setInterval(()=>{void api(`/attempts/${contest.id}/heartbeat`,{method:'POST'}).then(setAttempt).catch(()=>{setAttempt({status:'RECONNECT'});setMessage('Assessment connection lost. Reconnect to continue.');});},30000);
    return()=>{clearInterval(countdown);clearInterval(heartbeat);};
  },[contest?.id,attempt.status,user?.id]);
  useEffect(()=>{const changed=()=>setInFullscreen(Boolean(document.fullscreenElement));document.addEventListener('fullscreenchange',changed);return()=>document.removeEventListener('fullscreenchange',changed);},[]);
  useEffect(()=>{if(['SUBMITTED','EXPIRED'].includes(attempt.status)&&document.fullscreenElement)void document.exitFullscreen().catch(()=>{});},[attempt.status]);
  useEffect(()=>{
    if(attempt.status==='ACTIVE'&&attempt.expiresAt&&clock>=new Date(attempt.expiresAt).getTime())setAttempt({...attempt,status:'EXPIRED'});
  },[clock,attempt.status,attempt.expiresAt]);
  useEffect(()=>{if(attempt.status==='RECONNECT'&&contest){setSelected(null);setContestProblems([]);history.replaceState({},'',`/contest/${contest.id}`);}},[attempt.status]);
  async function loadAttemptProblems(found:Contest) {
    setPrivateResult(null);
    setMyContestStanding(null);
    setContestResultMessage('');
    const state:Attempt=await api(`/attempts/${found.id}`);
    if(state.status==='ACTIVE'&&monitoringEnabled(parsePolicy(found.proctoring_policy))){setAttempt({...state,status:'RECONNECT'});return [] as Problem[];}
    setAttempt(state);
    if(state.status==='ACTIVE'||(found.status==='ENDED'&&found.visibility!=='PRIVATE'))return await api<Problem[]>(`/contests/${found.id}/problems`);
    if(['SUBMITTED','EXPIRED'].includes(state.status)){
      if(found.visibility==='PRIVATE'){
        if(found.results_released){
          try{setPrivateResult(await api(`/invitations/results/${found.id}`));}
          catch(error){setContestResultMessage(`Could not load your released results: ${error instanceof Error?error.message:String(error)}`);}
        }else setContestResultMessage('Your assessment is submitted. Results will appear here after the contest closes and the organizer releases them.');
      }else{
        try{
          const rows=await api<Standing[]>(`/contests/${found.id}/standings`);
          const index=rows.findIndex(row=>row.handle===user?.handle);
          if(index>=0)setMyContestStanding({...rows[index],rank:index+1});
          else setContestResultMessage('Your score is not available in the latest standings yet. It may still be under review.');
        }catch(error){setContestResultMessage(`Could not load the latest standings: ${error instanceof Error?error.message:String(error)}`);}
      }
    }
    return [] as Problem[];
  }
  useEffect(() => {
    if (publicLoading || !routePending) return;
    if (/^\/problem\/(coding|mcq|repository)\//.test(route)) {
      const [, ,type,slug]=route.split('/');
      void api(`/problems/${type}/${encodeURIComponent(slug)}`).then((problem:Problem)=>setSelected(problem))
        .catch((error:unknown)=>setMessage(String(error))).finally(()=>setRoutePending(false));
    } else if (route.startsWith('/problems/')) {
      const found=problems.find(item=>item.slug===route.slice('/problems/'.length));
      setSelected(found||null); if (!found) setMessage('Problem not found.'); setRoutePending(false);
    } else if (/^\/contest\/[^/]+\/problems\//.test(route)) {
      const parts=route.split('/'); const found=contests.find(item=>item.id===parts[2]);
      if (!found) { setMessage('Contest not found.'); setRoutePending(false); return; }
      setContest(found);
      const typed=['coding','mcq','repository'].includes(parts[4]);
      const problemType=typed?parts[4]:undefined;
      const problemSlug=decodeURIComponent(parts[typed?5:4]||'');
      if(!user){setRoutePending(false);return;}
      void loadAttemptProblems(found).then((rows:Problem[])=>{
        setContestProblems(rows); setSelected(rows.find(item=>(item.id===problemSlug||item.slug===problemSlug)&&(!problemType||item.question_type?.toLowerCase()===problemType))||null);
      }).catch((error:unknown)=>setMessage(String(error))).finally(()=>setRoutePending(false));
    } else if (/^\/contest\/[^/]+\/ranking$/.test(route)) {
      const id=route.split('/')[2];
      const found=contests.find(item=>item.id===id);
      if (!found) { setMessage('Contest not found.'); setRoutePending(false); return; }
      setContest(found);
      void api(`/contests/${found.id}/standings`).then(setStandings)
        .catch((error:unknown)=>setMessage(String(error))).finally(()=>setRoutePending(false));
    } else if (route.startsWith('/contest/')) {
      const id=route.split('/')[2];
      const found=contests.find(item=>item.id===id);
      if (!found) { setMessage('Contest not found.'); setRoutePending(false); return; }
      setContest(found);
      if (!user) { setContestProblems([]); setRoutePending(false); return; }
      void loadAttemptProblems(found).then(setContestProblems)
        .catch((error:unknown)=>{setContestProblems([]);setMessage(String(error));}).finally(()=>setRoutePending(false));
    }
  },[publicLoading,problems,contests,user,routePending]);
  async function authenticate(kind: 'login' | 'register') {
    setLoading(true); setMessage('');
    try {
      const data = await api(`/auth/${kind}`, { method: 'POST', body: JSON.stringify(credentials) });
      if (kind === 'register') {if(data.verificationRequired){setRegistrationCodeSent(true);setVerificationCode('');setMessage('Check your inbox for the six-digit code from Online Judge.');}else{sessionStorage.setItem('registrationComplete','true');location.assign('/login');}return;}
      localStorage.setItem('accessToken', data.accessToken); localStorage.setItem('user', JSON.stringify(data.user));
      setToken(data.accessToken); setUser(data.user); location.assign(sessionStorage.getItem('pendingInvitation')?'/invite':'/problems');
    } catch (error) {
      if(kind==='login'&&error instanceof Error&&error.message==='Verify your email before signing in'){
        setVerifyMode(true);setMessage('Enter your verification code or request a new one.');
      }else setMessage(error instanceof Error?error.message:String(error));
    } finally { setLoading(false); }
  }
  async function completeRegistration(){
    setLoading(true);setMessage('');
    try{await api('/auth/register/verify',{method:'POST',body:JSON.stringify({email:credentials.email,code:verificationCode})});sessionStorage.setItem('registrationComplete','true');location.assign('/login');}catch(error){setMessage(error instanceof Error?error.message:String(error));}finally{setLoading(false);}
  }
  async function verifyEmail(){
    setLoading(true);setMessage('');
    try{await api('/auth/verify-email',{method:'POST',body:JSON.stringify({email:credentials.email,code:verificationCode})});location.assign('/login');}catch(error){setMessage(String(error));}finally{setLoading(false);}
  }
  async function resendEmail(){
    setLoading(true);setMessage('');
    try{await api('/auth/resend-verification',{method:'POST',body:JSON.stringify({email:credentials.email,password:credentials.password})});setMessage('A new verification code was sent.');}catch(error){setMessage(String(error));}finally{setLoading(false);}
  }
  function logout() {
    if(attempt.status==='ACTIVE')return;
    localStorage.removeItem('accessToken'); localStorage.removeItem('user');
    sessionStorage.removeItem('accessToken'); sessionStorage.removeItem('user');
    location.assign('/problems');
  }
  async function openProblem(problem: Problem, activeContest: Contest | null = null) {
    const type=problem.question_type==='MCQ'?'mcq':problem.question_type==='REPOSITORY'?'repository':'coding';
    if(activeContest&&attempt.status==='ACTIVE'){setSelected(problem);history.pushState({},'',`/contest/${activeContest.id}/problems/${type}/${problem.id}`);return;}
    location.assign(activeContest?`/contest/${activeContest.id}/problems/${type}/${encodeURIComponent(problem.id)}`:`/problem/${type}/${encodeURIComponent(problem.slug)}`);
  }
  async function openContest(value: Contest) {
    location.assign(`/contest/${value.id}`);
  }
  async function registerContest(value: Contest) {
    try { await api(value.visibility==='PRIVATE'?`/invitations/${value.invitation_id}/accept`:`/contests/${value.id}/register`, { method: 'POST' }); setRegistrations(current=>({...current,[value.id]:true})); location.assign(`/contest/${value.id}`); }
    catch (error) { setMessage(String(error)); }
  }
  async function startContest(value:Contest,consent=false,stream:MediaStream|null=null) {
    const state:Attempt=await api(`/attempts/${value.id}/start`,{method:'POST',body:JSON.stringify({consent})});setAttempt(state);
    if(state.status==='ACTIVE'){setCameraStream(stream);setClock(Date.now());setContestProblems(await api(`/contests/${value.id}/problems`));setMessage('');}
    else throw new Error(state.status==='WAITING'?'This contest has 20 active participants. Try again shortly.':state.status==='FULL'?'This contest has reached its participant limit.':'The attempt is unavailable.');
  }
  async function finishContest(value:Contest) {
    if(!window.confirm('Submit your assessment and end this attempt?'))return;
    try {if(proctorFlush.current)await Promise.race([proctorFlush.current(),new Promise(resolve=>setTimeout(resolve,4000))]);await api(`/attempts/${value.id}/finish`,{method:'POST'});setAttempt({status:'SUBMITTED'});location.assign(`/contest/${value.id}`);}catch(error){setMessage(String(error));}
  }
  async function restoreFullscreen(){try{await document.documentElement.requestFullscreen();}catch(error){setMessage(String(error));}}
  async function redeemInvitation() {
    const invitationToken=sessionStorage.getItem('pendingInvitation');
    if(!invitationToken){setMessage('Invitation link is missing.');return;}
    try{const result=await api('/invitations/redeem',{method:'POST',body:JSON.stringify({token:invitationToken})});sessionStorage.removeItem('pendingInvitation');location.assign(`/contest/${result.contestId}`);}catch(error){setMessage(String(error));}
  }
  function navigate(next: Page) { if(attempt.status==='ACTIVE')return;location.assign(({problems:'/problems',contests:'/contest',profile:`/user/${user?.handle||''}`,submission:'/problems',admin:'/admin',workspace:'/workspace',interview:'/interview',login:'/login',register:'/register',invite:'/invite',settings:'/settings',pricing:'/pricing',contact:'/contact'} as Record<Page,string>)[next]); }
  const isAdmin = user?.roles.includes('SUPER_ADMIN');
  const isMaker = user?.roles.includes('PERSONAL_CONTEST_MAKER');
  const monitoringPolicy=parsePolicy(contest?.proctoring_policy);
  function backFromProblem(){if(contest&&attempt.status==='ACTIVE'){setSelected(null);history.pushState({},'',`/contest/${contest.id}`);void api<Problem[]>(`/contests/${contest.id}/problems`).then(setContestProblems).catch(error=>setMessage(String(error)));}else location.assign(contest?`/contest/${contest.id}`:'/problems');}
  const remaining = attempt.expiresAt?Math.max(0,Math.floor((new Date(attempt.expiresAt).getTime()-clock)/1000)):0;
  const countdown = `${Math.floor(remaining/3600)}:${String(Math.floor(remaining/60)%60).padStart(2,'0')}:${String(remaining%60).padStart(2,'0')}`;
  const sectionProblems=problems.filter(problem=>(problem.question_type||'CODING')===problemSection);
  const categories=[...new Set(sectionProblems.map(problem=>problem.category||'DSA'))].sort();
  const normalizedProblemQuery=problemQuery.trim().toLowerCase();
  const matchingProblems=sectionProblems.filter((problem,index)=>{
    const categoryMatches=problemCategory==='ALL'||(problem.category||'DSA')===problemCategory;
    const difficultyMatches=problemDifficulty==='ALL'||problem.difficulty===problemDifficulty;
    const textMatches=`${problem.slug} ${problem.repository_name||''} ${summary(problem.statement_md)} ${problem.category||''} ${problem.topic_tags||''}`.toLowerCase().includes(normalizedProblemQuery);
    const numericId= /^\d+$/.test(normalizedProblemQuery) && index+1===Number(normalizedProblemQuery);
    const uuidId=/^[0-9a-f-]{8,}$/i.test(normalizedProblemQuery) && problem.id.toLowerCase().startsWith(normalizedProblemQuery);
    return categoryMatches && difficultyMatches && (!normalizedProblemQuery||numericId||uuidId||textMatches);
  });
  return <div className={'app'+(selected?' workspace-open':'')}><header className="topbar"><div className="brand"><img className="brand-mark" src="/brand-mark.svg" alt="" width={34} height={34}/><strong>Online Judge</strong></div>
    <nav><button disabled={attempt.status==='ACTIVE'} className={page === 'problems' ? 'active' : ''} onClick={() => navigate('problems')}>Problems</button>
      <button disabled={attempt.status==='ACTIVE'} className={page === 'contests' ? 'active' : ''} onClick={() => navigate('contests')}>Contests</button>
      <button disabled={attempt.status==='ACTIVE'} className={page==='pricing'?'active':''} onClick={()=>navigate('pricing')}>Pricing</button>
      <button disabled={attempt.status==='ACTIVE'} className={page==='contact'?'active':''} onClick={()=>navigate('contact')}>Contact Us</button>
      {isAdmin && <button disabled={attempt.status==='ACTIVE'} className={page === 'admin' ? 'active' : ''} onClick={() => navigate('admin')}>Admin</button>}
      {user&&!isAdmin&&<button disabled={attempt.status==='ACTIVE'} className={page==='workspace'?'active':''} onClick={()=>navigate('workspace')}>My workspace</button>}
      {user&&!isAdmin&&<button disabled={attempt.status==='ACTIVE'} className={page==='interview'?'active':''} onClick={()=>navigate('interview')}>Interview preview</button>}
      <button disabled={attempt.status==='ACTIVE'} className={page==='settings'?'active':''} onClick={()=>navigate('settings')}>Settings</button>
    </nav>{contest&&attempt.status==='ACTIVE'&&<div className="assessment-actions"><span className="assessment-clock" aria-label="Remaining assessment time">{countdown}</span><button className="finish-assessment" onClick={()=>void finishContest(contest)}>Finish assessment</button></div>}<div className="account">{user ? <><button disabled={attempt.status==='ACTIVE'} className={'account-profile '+(page==='profile'?'active':'')} onClick={() => navigate('profile')}><span className="account-avatar">{user.handle.slice(0,1).toUpperCase()}</span>{user.handle}</button><button disabled={attempt.status==='ACTIVE'} onClick={logout}>Sign out</button></> : <button className="primary small" onClick={() => navigate('login')}>Sign in</button>}</div></header>{contest&&attempt.status==='ACTIVE'&&monitoringEnabled(monitoringPolicy)&&<ProctoringMonitor key={attempt.attemptId} api={api} contestId={contest.id} policy={monitoringPolicy} stream={cameraStream} active={attempt.status==='ACTIVE'} registerFlush={handler=>{proctorFlush.current=handler;}}/>}
    {contest&&attempt.status==='ACTIVE'&&monitoringPolicy.fullscreen&&!inFullscreen&&<div className="fullscreen-gate" role="dialog" aria-modal="true" aria-label="Fullscreen required"><div><h2>Return to fullscreen</h2><p>Your assessment timer is still running. Restore fullscreen to continue.</p><button className="primary" onClick={()=>void restoreFullscreen()}>Return to fullscreen</button><button className="finish-assessment" onClick={()=>void finishContest(contest)}>Finish assessment</button></div></div>}<main>{contest&&!selected&&attempt.status!=='ACTIVE'&&<button className="contest-back-button" onClick={()=>location.assign(route.endsWith('/ranking')?`/contest/${contest.id}`:'/contest')}>{route.endsWith('/ranking')?'← Back to contest':'← Back to contests'}</button>}
      {!selected && page!=='profile' && page!=='submission' && page!=='settings' && page!=='notfound' && !(page==='workspace'&&isAdmin) && (page!=='admin'||isAdmin) && <><div className="intro"><span className="eyebrow">Online Judge</span><h1>{contest ? (contest.title||contest.slug) : page === 'problems' ? 'Practice problems' : page === 'contests' ? 'Contests' : page === 'admin' ? 'Manage platform' : page === 'workspace' ? 'My workspace' : page==='interview'?interviewInvitationToken?'AI interview':'Voice interview preview':page === 'invite' ? 'Contest invitation' : page==='pricing'?'Plans and pricing':page==='contact'?'Contact our business team':page === 'login' ? 'Welcome back' : 'Create an account'}</h1>
      <p>{contest ? `${contest.format==='MIXED'?'Coding + MCQ':contest.format} contest · ${new Date(contest.starts_at).toLocaleString()} to ${new Date(contest.ends_at).toLocaleString()}` : page === 'problems' ? 'Practice DSA, multiple-choice questions, and code debugging.' : page === 'contests' ? 'Join a contest and track your progress.' : page === 'admin' ? 'Create problems and contests with fixed revisions.' : page === 'workspace' ? isMaker ? 'Create and manage your private question bank.' : 'Your private workspace and subscription access.' : page==='interview'?interviewInvitationToken?'Complete your private interview with an AI interviewer.':'Test speech recognition, spoken prompts, and private transcript recovery.':page==='pricing'||page==='contact'?'Manual subscriptions with personal support from our business team.':'Use your account to enter contests and submit solutions.'}</p></div>
      {message && <div className="message" role="status">{message}</div>}</>}
      {routePending ? <section className="panel empty">Loading…</section>
      : selected&&selected.question_type==='REPOSITORY' ? <RepositoryChallenge key={selected.id} contestId={contest?.id||null} problemId={selected.id} statement={selected.statement_md} api={api} active={!contest||attempt.status==='ACTIVE'} signedIn={!!user} onSignIn={()=>navigate('login')} onBack={backFromProblem}/>
      : selected ? <SolveWorkspace key={`${selected.id}:${user?.id||'anonymous'}:${contest?.id||'practice'}`} draftOwner={user?.id} problem={selected} contestId={contest?.id??null} canRun={!!user&&(!contest||attempt.status==='ACTIVE')} api={api} onBack={backFromProblem}/>
      : contest&&route.endsWith('/ranking') ? <section className="panel contest-ranking"><div className="panel-head"><span>Rankings</span><span>{standings.length} participants</span></div>{standings.length ? <div className="ranking-table-wrap"><table><thead><tr><th>Rank</th><th>Username</th><th>Solved</th><th>Points</th><th>Penalty</th></tr></thead><tbody>{standings.map((row,index)=><tr key={row.handle}><td><span className="rank-number">{index+1}</span></td><td><a className="ranking-user-link" href={`/user/${encodeURIComponent(row.handle)}`} target="_blank" rel="noopener noreferrer">{row.handle} ↗</a></td><td>{row.solved}</td><td>{row.points}</td><td>{row.penalty}</td></tr>)}</tbody></table></div>:<p className="empty">No rankings available yet.</p>}</section>
      : contest ? <section className="panel contest-problem-panel"><div className="panel-head"><span>Assessment</span><div className="contest-navigation">{user&&!registrations[contest.id]&&<button className="primary" onClick={()=>void registerContest(contest)}>{contest.visibility==='PRIVATE'?'Accept invitation':'Register'}</button>}{registrations[contest.id]&&<span className="registered-label"><span aria-hidden="true">✓</span> Registered</span>}{contest.visibility!=='PRIVATE'&&<button className="secondary ranking-action" onClick={()=>location.assign(`/contest/${contest.id}/ranking`)}>Ranking</button>}</div></div>
      {contest.description&&<div className="assessment-start"><p>{contest.description}</p>{contest.instructions&&<p>{contest.instructions}</p>}</div>}
      {user&&registrations[contest.id]&&['NOT_STARTED','WAITING','RECONNECT'].includes(attempt.status)&&Date.now()>=new Date(contest.starts_at).getTime()&&Date.now()<new Date(contest.ends_at).getTime()&&(monitoringEnabled(monitoringPolicy)?<MonitoringDeviceCheck key={contest.id} policy={monitoringPolicy} reconnect={attempt.status==='RECONNECT'} onStart={(consent,media)=>startContest(contest,consent,media)}/>:<div className="assessment-start"><p>{attempt.status==='RECONNECT'?'Your previous attempt can be reconnected.':'Starting the assessment reserves a seat in this contest and begins your timer.'}</p><button className="primary" onClick={()=>void startContest(contest).catch(error=>setMessage(String(error)))}>{attempt.status==='RECONNECT'?'Reconnect':'Start assessment'}</button></div>)}
      {['SUBMITTED','EXPIRED'].includes(attempt.status)&&<section className="assessment-result-panel" aria-labelledby="assessment-result-title"><div className="assessment-result-heading"><div><span className="eyebrow">Assessment complete</span><h2 id="assessment-result-title">Your result</h2></div><span className="assessment-result-status">{attempt.status==='SUBMITTED'?'Submitted':'Time ended'}</span></div>{privateResult||myContestStanding?<div className="assessment-result-stats">{privateResult?<><div><small>Total points</small><strong>{privateResult.points}</strong></div><div><small>Questions solved</small><strong>{privateResult.solved}</strong></div><div><small>Result status</small><strong>{privateResult.status}</strong></div></>:<><div><small>Your rank</small><strong>#{myContestStanding?.rank}</strong></div><div><small>Total points</small><strong>{myContestStanding?.points}</strong></div><div><small>Questions solved</small><strong>{myContestStanding?.solved}</strong></div></>}</div>:<p className="assessment-result-message" role="status">{contestResultMessage||'Your result is being prepared. Please check back shortly.'}</p>}{privateResult?.mcq_results?.length?<div className="assessment-question-results"><h3>Question results</h3>{privateResult.mcq_results.map(item=><div className="assessment-question-result" key={item.slug}><strong><span className={item.is_correct?'result-correct':'result-incorrect'}>{item.is_correct?'✓':'×'}</span>{title(item.slug)} · {item.marks} marks</strong><p>{item.explanation||(item.is_correct?'Correct answer':'Incorrect answer')}</p></div>)}</div>:null}</section>}
      {contestProblems.length ? contestProblems.map((problem,index) => <button className={`list-row contest-question-row${problem.attempted?' attempted':''}`} key={problem.id} onClick={() => openProblem(problem, contest)}><span className={`position${problem.attempted?' completed':''}`}>{problem.attempted?'✓':index+1}</span><span className="contest-problem-copy"><strong>{title(problem.slug)}</strong><small>{problem.question_type==='MCQ'?`MCQ · ${problem.category||'General'}`:problem.question_type==='REPOSITORY'?(problem.ai_enabled?'AI-assisted debugging':'Code debugging'):'Coding'} · {problem.points} points{problem.is_optional?' · Optional — skipping will not reduce your score':''}</small></span><span className="open-arrow">{problem.attempted?'Attempted · Open →':'Open →'}</span></button>) : !['SUBMITTED','EXPIRED'].includes(attempt.status)&&<p className="empty">{registrations[contest.id]?'Questions are available during your active attempt.':user?'Register or accept your invitation to participate.':'Sign in to participate.'}</p>}</section>
      : page === 'problems' ? <section className="panel problem-catalog">
        <div className="problem-catalog-intro"><div><h2>Problem catalog</h2><p>{problemSection==='REPOSITORY'?'Investigate multi-file projects, repair subtle defects and run the tests.':'Browse public questions, search by topic, and open a problem to get started.'}</p></div><span className="catalog-total">{publicLoading?'…':`${problems.length} questions`}</span></div>
        <div className="problem-section-tabs" role="tablist" aria-label="Question type"><button className={problemSection==='CODING'?'active':''} onClick={()=>{setProblemSection('CODING');setProblemCategory('ALL');setProblemDifficulty('ALL');}}>Coding <span>{problems.filter(problem=>(problem.question_type||'CODING')==='CODING').length}</span></button><button className={problemSection==='MCQ'?'active':''} onClick={()=>{setProblemSection('MCQ');setProblemCategory('ALL');setProblemDifficulty('ALL');}}>MCQ <span>{problems.filter(problem=>problem.question_type==='MCQ').length}</span></button><button className={problemSection==='REPOSITORY'?'active':''} onClick={()=>{setProblemSection('REPOSITORY');setProblemCategory('ALL');setProblemDifficulty('ALL');}}>Code debugging <span>{problems.filter(problem=>problem.question_type==='REPOSITORY').length}</span></button></div>
        <div className="problem-tools"><label className="problem-search"><span aria-hidden="true">⌕</span><input aria-label="Search questions" value={problemQuery} onChange={event=>setProblemQuery(event.target.value)} placeholder={`Search ${problemSection==='MCQ'?'MCQs':problemSection==='REPOSITORY'?'debugging problems':'coding problems'}…`}/></label>{problemSection==='REPOSITORY'?<label className="problem-filter"><span>Difficulty</span><select aria-label="Filter by difficulty" value={problemDifficulty} onChange={event=>setProblemDifficulty(event.target.value)}><option value="ALL">All levels</option><option value="EASY">Easy</option><option value="MEDIUM">Medium</option><option value="HARD">Hard</option></select></label>:<label className="problem-filter"><span>Category</span><select aria-label="Filter by category" value={problemCategory} onChange={event=>setProblemCategory(event.target.value)}><option value="ALL">All categories</option>{categories.map(category=><option key={category} value={category}>{category.replaceAll('-',' ')}</option>)}</select></label>}</div>
        <div className="panel-head"><span>{problemSection==='CODING'?'DSA coding problems':problemSection==='REPOSITORY'?'Code debugging problems':'Multiple-choice questions'}</span><span>{publicLoading?'Loading…':`${matchingProblems.length} of ${sectionProblems.length} shown`}</span></div>
        {publicLoading?<p className="empty">Loading problems…</p>:matchingProblems.length ? <div className="problem-list">{matchingProblems.map(problem=>{const index=sectionProblems.findIndex(item=>item.id===problem.id);return <button className={"problem-card-row"+(problemSection==='REPOSITORY'?' repository-card-row':'')} key={problem.id} onClick={()=>openProblem(problem)}><span className="problem-index">{String(index+1).padStart(2,'0')}</span><span className="problem-row-copy"><strong>{problem.repository_name||title(problem.slug)}</strong><small>{summary(problem.statement_md)||'Open this question to view its details.'}</small></span><span className="problem-tags"><span className="problem-tag">{problemSection==='MCQ'?(problem.category||'MCQ'):(problem.difficulty||'MEDIUM')}</span>{problemSection==='CODING'&&<span className="problem-tag muted">{problem.category||'DSA'}</span>}{problemSection==='REPOSITORY'&&<>{problem.ai_enabled&&<span className="problem-tag muted">AI assistance</span>}<span className="problem-tag muted">{problem.framework_count===3?'3 frameworks':'Python 3'}</span>{problem.seeded_bug_count&&<span className="problem-tag muted">{problem.seeded_bug_count} bugs</span>}{problem.estimated_minutes&&<span className="problem-tag muted">{problem.estimated_minutes} min</span>}</>}</span><span className="open-arrow">Open <b aria-hidden="true">→</b></span></button>;})}</div> : <div className="problem-empty"><span>⌕</span><strong>{sectionProblems.length?'No questions match those filters':'No public questions yet'}</strong><p>{sectionProblems.length?'Try another search term or choose a different category.':'New questions will appear here as they are published.'}</p>{(problemQuery||problemCategory!=='ALL'||problemDifficulty!=='ALL')&&<button className="secondary" onClick={()=>{setProblemQuery('');setProblemCategory('ALL');setProblemDifficulty('ALL');}}>Clear filters</button>}</div>}
      </section>
      : page === 'contests' ? <div className="cards">{contests.length ? contests.map(value => {const registered=registrations[value.id]===true;const live=Date.now()>=new Date(value.starts_at).getTime()&&Date.now()<new Date(value.ends_at).getTime();return <section className={'panel contest-card '+(registered?'registered':live?'live':'')} key={value.id}><div className="contest-status-line"><span className="pill">{value.visibility==='PRIVATE'?'INVITED · ':''}{value.format==='MIXED'?'CODING + MCQ':value.format}</span>{live&&<span className="live-label">LIVE</span>}{registered&&<span className="registered-label"><span aria-hidden="true">✓</span> Registered</span>}</div><h2>{value.title||value.slug}</h2><p>{new Date(value.starts_at).toLocaleString()}<br/>Ends {new Date(value.ends_at).toLocaleString()}</p><div className="card-foot"><button className="secondary" onClick={() => openContest(value)}>Details</button>{user&&(registered?<button className="primary" onClick={()=>openContest(value)}>Enter</button>:<button className="primary" onClick={()=>void registerContest(value)}>{value.visibility==='PRIVATE'?'Accept invitation':'Register'}</button>)}{!user&&<button className="primary" onClick={()=>navigate('login')}>Sign in to register</button>}</div></section>;}) : <section className="panel empty">No scheduled contests yet.</section>}</div>
      : page === 'settings' ? <SettingsPage/>
      : page === 'interview'&&interviewInvitationToken ? <VoiceInterviewPage api={api} invitationToken={interviewInvitationToken}/>
      : page === 'interview'&&user&&!isAdmin ? <VoiceInterviewPage api={api}/>
      : page === 'interview'&&isAdmin ? <section className="panel auth-panel"><h2>Candidate access required</h2><p>Sign in with a candidate account to try the voice interview preview.</p><button className="primary" onClick={()=>navigate('admin')}>Open Admin</button></section>
      : page === 'interview' ? <section className="panel auth-panel"><h2>Sign in to continue</h2><p>The voice interview preview saves transcripts privately to your account.</p><button className="primary" onClick={()=>navigate('login')}>Sign in</button></section>
      : page === 'pricing' ? <PricingPage api={api}/>
      : page === 'contact' ? <PricingPage api={api} contactOnly/>
      : page === 'profile' ? <ProfilePage handle={route.slice('/user/'.length)} api={api}/>
      : page === 'submission' ? <SubmissionPage id={route.slice('/submission_id/'.length)} api={api}/>
      : page === 'invite' ? <section className="panel auth-panel"><h2>Accept a private assessment invitation</h2><p>Sign in using the email address for which this invitation was issued.</p>{user?<button className="primary" onClick={()=>void redeemInvitation()}>Accept invitation</button>:<><button className="primary" onClick={()=>navigate('login')}>Sign in</button><button className="link" onClick={()=>navigate('register')}>Create account</button></>}</section>
      : page === 'workspace' && user && isAdmin ? <section className="panel auth-panel"><h2>Workspace unavailable</h2><p>Administrator accounts do not have a personal workspace.</p><button className="primary" onClick={()=>navigate('admin')}>Open Admin</button></section>
      : page === 'workspace' && user && isMaker ? <AdminPortal key="maker" api={api} roles={user.roles} onChanged={loadPublic} maker/>
      : page === 'workspace' && user ? <WorkspaceAccessPreview/>
      : page === 'workspace' ? <section className="panel auth-panel"><h2>Workspace sign in</h2><button className="primary" onClick={()=>navigate('login')}>Sign in</button></section>
      : page === 'admin' && isAdmin ? <AdminPortal api={api} roles={user?.roles||[]} onChanged={loadPublic}/>
      : page === 'admin' || page === 'notfound' ? <section className="panel auth-panel"><h2>Page not found</h2><p>This page doesn’t exist or is unavailable.</p><button className="primary" onClick={()=>location.assign('/problems')}>Back to problems</button></section>
       : verifyMode ? <section className="panel auth-panel"><h2>Verify your email</h2><p>Enter the six-digit code sent by the Online Judge platform.</p><form onSubmit={event=>{event.preventDefault();void verifyEmail();}}><label>Email<input required type="email" value={credentials.email} onChange={event=>setCredentials({...credentials,email:event.target.value})}/></label><label>Verification code<input required inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" maxLength={6} value={verificationCode} onChange={event=>setVerificationCode(event.target.value.replace(/[^0-9]/g,''))}/></label><button className="primary" disabled={loading}>Verify email</button></form><label>Password (to request a new code)<input type="password" value={credentials.password} onChange={event=>setCredentials({...credentials,password:event.target.value})}/></label><button className="secondary" disabled={loading||!credentials.email||!credentials.password} onClick={()=>void resendEmail()}>Resend code</button><button className="link" onClick={()=>setVerifyMode(false)}>Back to sign in or registration</button></section> : page==='register' ? <section className="panel auth-panel"><h2>Create account</h2>
        <form onSubmit={event=>{event.preventDefault();void (registrationCodeSent?completeRegistration():authenticate('register'));}}>
          <label>Handle<input required minLength={3} maxLength={64} disabled={registrationCodeSent} value={credentials.handle} onChange={event=>setCredentials({...credentials,handle:event.target.value})}/></label>
          <label>Email<input required type="email" maxLength={320} disabled={registrationCodeSent} value={credentials.email} onChange={event=>setCredentials({...credentials,email:event.target.value})}/></label>
          <label>Password<input required type="password" maxLength={128} disabled={registrationCodeSent} value={credentials.password} onChange={event=>setCredentials({...credentials,password:event.target.value})}/></label>
          {registrationCodeSent&&<label>Email verification code<input autoFocus required inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" maxLength={6} placeholder="6-digit code" value={verificationCode} onChange={event=>setVerificationCode(event.target.value.replace(/[^0-9]/g,''))}/></label>}
          <button className="primary" disabled={loading}>{registrationCodeSent?'Verify & create account':'Verify email'}</button>
          {registrationCodeSent&&<div className="auth-links"><button type="button" className="link" disabled={loading} onClick={()=>void authenticate('register')}>Resend code</button><button type="button" className="link" disabled={loading} onClick={()=>{setRegistrationCodeSent(false);setVerificationCode('');setMessage('');}}>Edit details</button></div>}
        </form><div className="auth-links"><button className="link" onClick={()=>navigate('login')}>Sign in</button></div>
      </section> : <section className="panel auth-panel"><h2>Sign in</h2><form onSubmit={event=>{event.preventDefault();void authenticate('login');}}><label>Email<input required type="email" value={credentials.email} onChange={event=>setCredentials({...credentials,email:event.target.value})}/></label><label>Password<input required type="password" value={credentials.password} onChange={event=>setCredentials({...credentials,password:event.target.value})}/></label><button className="primary" disabled={loading}>Sign in</button></form><div className="auth-links"><button className="link" onClick={()=>navigate('register')}>Create account</button></div></section>}
    </main><footer><img src="/brand-mark.svg" alt="" width={20} height={20}/> Online Judge</footer></div>;
}

function ProfilePage({handle,api}:{handle:string;api:(path:string,options?:RequestInit)=>Promise<any>}) {
  const [profile,setProfile]=useState<PublicProfile|null>(null);
  const [page,setPage]=useState(1);
  const [result,setResult]=useState<SubmissionPage|null>(null);
  const [error,setError]=useState('');
  const [loading,setLoading]=useState(true);
  const [refresh,setRefresh]=useState(0);
  useEffect(()=>{ void api(`/users/${encodeURIComponent(handle)}`).then(setProfile).catch((reason:unknown)=>setError(String(reason))); },[handle]);
  useEffect(()=>{ setLoading(true); void api(`/users/${encodeURIComponent(handle)}/submissions?page=${page}`).then(setResult).catch((reason:unknown)=>setError(String(reason))).finally(()=>setLoading(false)); },[handle,page,refresh]);
  if (error) return <section className="panel empty">{error}</section>;
  return <div className="profile-page">
    <section className="profile-hero panel"><div className="profile-avatar">{handle.slice(0,1).toUpperCase()}</div><div><h1>{profile?.handle||handle}</h1><p>Practice progress and code submissions.</p></div></section>
    <div className="profile-stats"><div className="panel"><strong>{profile?.solved??'—'}</strong><span>Problems solved</span></div><div className="panel"><strong>{profile?.submissions??'—'}</strong><span>Submissions</span></div><div className="panel"><strong>{profile&&profile.submissions?Math.round(profile.accepted/profile.submissions*100):0}%</strong><span>Accepted attempts</span></div></div>
    <section className="panel profile-activity"><div className="profile-tabs"><strong>Submissions</strong><button className="profile-refresh" onClick={()=>setRefresh(value=>value+1)}>Refresh</button></div><h2>Submission history</h2>
      {loading ? <p className="empty">Loading submissions…</p> : result?.items.length ? <div className="profile-submission-list">{result.items.map(item=><a key={item.id} href={`/submission_id/${item.id}`} target="_blank" rel="noopener noreferrer" className="profile-submission"><span className={'profile-status '+(item.verdict==='ACCEPTED'?'good':item.verdict?'bad':'waiting')}>{item.verdict==='ACCEPTED'?'✓':item.verdict?'×':'…'}</span><span className="profile-submission-main"><strong>{title((item as Submission&{problem_slug?:string}).problem_slug||'Problem')}</strong><small>{new Date(item.submitted_at).toLocaleString()} · {item.language_profile}</small></span><span className={'profile-verdict '+(item.verdict==='ACCEPTED'?'good':item.verdict?'bad':'waiting')}>{displayVerdict(item.verdict)}</span></a>)}</div> : <p className="empty">No public submissions yet.</p>}
      <div className="profile-pagination"><button disabled={page<=1||loading} onClick={()=>setPage(value=>value-1)}>← Previous</button><span>Page {page} of {Math.max(1,result?.totalPages??1)}</span><button disabled={loading||page>=(result?.totalPages??1)} onClick={()=>setPage(value=>value+1)}>Next →</button></div>
    </section>
  </div>;
}

function SubmissionPage({id,api}:{id:string;api:(path:string,options?:RequestInit)=>Promise<any>}) {
  const {editorTheme}=usePreferences();
  const [item,setItem]=useState<(Submission&{handle:string;problem_slug:string})|null>(null);
  const [error,setError]=useState('');
  useEffect(()=>{ void api(`/users/by-submission/${encodeURIComponent(id)}`).then(setItem).catch((reason:unknown)=>setError(String(reason))); },[id]);
  if (error) return <section className="panel empty">{error}</section>;
  if (!item) return <section className="panel empty">Loading submission…</section>;
  const language=item.language_profile==='python3'?python():item.language_profile==='java21'?java():cpp();
  return <article className="submission-page panel"><a className="submission-back" href={`/user/${encodeURIComponent(item.handle)}`}>← {item.handle}'s submissions</a><h1>Submission details</h1><div className="submission-facts"><div><span>Problem</span><a href={`/problems/${encodeURIComponent(item.problem_slug)}`}>{title(item.problem_slug)} ↗</a></div><div><span>Submitted</span><strong>{new Date(item.submitted_at).toLocaleString()}</strong></div><div><span>Language</span><strong>{item.language_profile}</strong></div><div><span>Result</span><strong className={item.verdict==='ACCEPTED'?'good':item.verdict?'bad':'waiting'}>{displayVerdict(item.verdict)}</strong></div></div>{item.verdict==='WRONG_ANSWER'&&item.failed_test_case!=null&&<div className="failed-test-case public-failed-case"><strong>Wrong Answer</strong><span>Failed on test case {item.failed_test_case}</span></div>}<div className="submission-code-title"><strong>Submitted code</strong>{item.passed_tests!=null&&<span>{item.passed_tests} / {item.total_tests} test cases passed</span>}</div><CodeMirror value={item.source_code||''} theme={editorTheme==='dark'?oneDark:'light'} extensions={[language]} editable={false} basicSetup={{lineNumbers:true,foldGutter:false}}/></article>;
}

createRoot(document.getElementById('root')!).render(<React.StrictMode><PreferencesProvider><App/></PreferencesProvider></React.StrictMode>);
