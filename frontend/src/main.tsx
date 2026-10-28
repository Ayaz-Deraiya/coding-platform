import React, { useEffect, useState } from 'react';
import { createRoot } from 'react-dom/client';
import SolveWorkspace from './SolveWorkspace';
import AdminPortal from './AdminPortal';
import CodeMirror from '@uiw/react-codemirror';
import { cpp } from '@codemirror/lang-cpp';
import { java } from '@codemirror/lang-java';
import { python } from '@codemirror/lang-python';
import { oneDark } from '@codemirror/theme-one-dark';
import './style.css';

const API = (import.meta.env.VITE_API_URL || '/api/v1').replace(/\/+$/, '');
type User = { id: string; handle: string; roles: string[] };
function savedAuth(key: 'accessToken' | 'user'): string | null {
  return localStorage.getItem(key) ?? sessionStorage.getItem(key);
}
type PublicProfile = { handle:string; submissions:number; accepted:number; solved:number };
type SubmissionPage = { items:Submission[]; page:number; total:number; totalPages:number };
type Problem = { id: string; slug: string; statement_md: string; checker_type?: string; position?: number; points?: number; question_type?: 'CODING'|'MCQ'; category?: string; difficulty?: string; visibility?: string; mcq_options?: string[]|string; mcq_multiple?: boolean };
type Contest = { id: string; slug: string; status: string; starts_at: string; ends_at: string; format: string };
type Submission = { id: string; problem_id: string; submitted_at: string; state: string; verdict: string | null; language_profile: string; source_code?: string; passed_tests?: number; total_tests?: number; failed_test_case?: number | null };
type Standing = { handle: string; solved: number; points: number; penalty: number };
type Page = 'problems' | 'contests' | 'profile' | 'submission' | 'admin' | 'login' | 'register';
if (location.pathname === '/') history.replaceState({},'', '/problems');
const route = decodeURIComponent(location.pathname);
const initialPage:Page = route.startsWith('/user/') ? 'profile' : route.startsWith('/submission_id/') ? 'submission' : route.startsWith('/contest') ? 'contests' : route === '/admin' ? 'admin' : route === '/login' ? 'login' : route === '/register' ? 'register' : 'problems';
const title = (slug:string) => slug.split('-').map(word=>word[0]?.toUpperCase()+word.slice(1)).join(' ');
const displayVerdict = (value?:string|null) => value ? value.toLowerCase().split('_').map(word=>word[0].toUpperCase()+word.slice(1)).join(' ') : 'Judging';
const summary = (statement:string) => statement.replace(/^##\s+(?:Problem|Question)\s*/,'').split(/^##\s+/m)[0].replace(/`/g,'').trim();

function App() {
  const [token, setToken] = useState(savedAuth('accessToken') || '');
  const [user, setUser] = useState<User | null>(() => { try { return JSON.parse(savedAuth('user') || 'null'); } catch { return null; } });
  const [page] = useState<Page>(initialPage);
  const [problems, setProblems] = useState<Problem[]>([]);
  const [publicLoading, setPublicLoading] = useState(true);
  const [contests, setContests] = useState<Contest[]>([]);
  const [registrations,setRegistrations] = useState<Record<string,boolean>>({});
  const [problemSection,setProblemSection] = useState<'CODING'|'MCQ'>(()=>route.startsWith('/problem/mcq/')?'MCQ':'CODING');
  const [problemQuery,setProblemQuery] = useState('');
  const [problemCategory,setProblemCategory] = useState('ALL');
  const [routePending,setRoutePending] = useState(/^\/problems\/|^\/problem\/|^\/contest\//.test(route));
  const [selected, setSelected] = useState<Problem | null>(null);
  const [contest, setContest] = useState<Contest | null>(null);
  const [contestProblems, setContestProblems] = useState<Problem[]>([]);
  const [standings, setStandings] = useState<Standing[]>([]);
  const [message, setMessage] = useState('');
  const [loading, setLoading] = useState(false);
  const [credentials, setCredentials] = useState({ handle: '', email: '', password: '' });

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
    const adminRead=path==='/problems/admin'||path==='/contests/admin';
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
      const [coding,mcq,contestList]=await Promise.all([api('/problems/coding'),api('/problems/mcq'),api('/contests')]);
      setProblems([...(coding as Problem[]),...(mcq as Problem[])]);
      setContests(contestList);
    }
    catch (error) { setMessage(String(error)); }
    finally { setPublicLoading(false); }
  }
  useEffect(() => { void loadPublic(); }, []);
  useEffect(() => {
    if(!user){setRegistrations({});return;}
    let cancelled=false;
    void Promise.all(contests.map(async value=>{
      try { const result=await api(`/contests/${value.id}/registration`); return [value.id,Boolean(result.registered)] as const; }
      catch { return [value.id,false] as const; }
    })).then(rows=>{if(!cancelled)setRegistrations(Object.fromEntries(rows));});
    return ()=>{cancelled=true;};
  },[contests,user]);
  useEffect(() => {
    if (publicLoading || !routePending) return;
    if (/^\/problem\/(coding|mcq)\//.test(route)) {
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
      const typed=parts[4]==='coding'||parts[4]==='mcq';
      const problemType=typed?parts[4]:undefined;
      const problemSlug=decodeURIComponent(parts[typed?5:4]||'');
      void api(`/contests/${found.id}/problems`).then((rows:Problem[])=>{
        setContestProblems(rows); setSelected(rows.find(item=>item.slug===problemSlug&&(!problemType||item.question_type?.toLowerCase()===problemType))||null);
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
      void api(`/contests/${found.id}/problems`).then(setContestProblems)
        .catch((error:unknown)=>{setContestProblems([]);setMessage(String(error));}).finally(()=>setRoutePending(false));
    }
  },[publicLoading,problems,contests,user,routePending]);
  async function authenticate(kind: 'login' | 'register') {
    setLoading(true); setMessage('');
    try {
      const data = await api(`/auth/${kind}`, { method: 'POST', body: JSON.stringify(credentials) });
      if (kind === 'register') { location.assign('/login'); return; }
      localStorage.setItem('accessToken', data.accessToken); localStorage.setItem('user', JSON.stringify(data.user));
      setToken(data.accessToken); setUser(data.user); location.assign('/problems');
    } catch (error) { setMessage(String(error)); } finally { setLoading(false); }
  }
  function logout() {
    localStorage.removeItem('accessToken'); localStorage.removeItem('user');
    sessionStorage.removeItem('accessToken'); sessionStorage.removeItem('user');
    location.assign('/problems');
  }
  async function openProblem(problem: Problem, activeContest: Contest | null = null) {
    const type=problem.question_type==='MCQ'?'mcq':'coding';
    location.assign(activeContest?`/contest/${activeContest.id}/problems/${type}/${encodeURIComponent(problem.slug)}`:`/problem/${type}/${encodeURIComponent(problem.slug)}`);
  }
  async function openContest(value: Contest) {
    location.assign(`/contest/${value.id}`);
  }
  async function registerContest(value: Contest) {
    try { await api(`/contests/${value.id}/register`, { method: 'POST' }); setRegistrations(current=>({...current,[value.id]:true})); location.assign(`/contest/${value.id}`); }
    catch (error) { setMessage(String(error)); }
  }
  function navigate(next: Page) { location.assign(({problems:'/problems',contests:'/contest',profile:`/user/${user?.handle||''}`,submission:'/problems',admin:'/admin',login:'/login',register:'/register'} as Record<Page,string>)[next]); }
  const isAdmin = user?.roles.some(role => ['AUTHOR', 'CONTEST_ADMIN', 'PLATFORM_ADMIN'].includes(role));
  const sectionProblems=problems.filter(problem=>(problem.question_type||'CODING')===problemSection);
  const categories=[...new Set(sectionProblems.map(problem=>problem.category||'DSA'))].sort();
  const normalizedProblemQuery=problemQuery.trim().toLowerCase();
  const matchingProblems=sectionProblems.filter((problem,index)=>{
    const categoryMatches=problemCategory==='ALL'||(problem.category||'DSA')===problemCategory;
    const textMatches=`${problem.slug} ${summary(problem.statement_md)} ${problem.category||''}`.toLowerCase().includes(normalizedProblemQuery);
    const numericId= /^\d+$/.test(normalizedProblemQuery) && index+1===Number(normalizedProblemQuery);
    const uuidId=/^[0-9a-f-]{8,}$/i.test(normalizedProblemQuery) && problem.id.toLowerCase().startsWith(normalizedProblemQuery);
    return categoryMatches && (!normalizedProblemQuery||numericId||uuidId||textMatches);
  });
  return <div className={'app'+(selected?' workspace-open':'')}><header className="topbar"><div className="brand"><span className="brand-mark">{'{}'}</span><strong>Bhantar Judge</strong></div>
    <nav><button className={page === 'problems' ? 'active' : ''} onClick={() => navigate('problems')}>Problems</button>
      <button className={page === 'contests' ? 'active' : ''} onClick={() => navigate('contests')}>Contests</button>
      {(isAdmin||page==='admin') && <button className={page === 'admin' ? 'active' : ''} onClick={() => navigate('admin')}>Admin</button>}
    </nav><div className="account">{user ? <><button className={'account-profile '+(page==='profile'?'active':'')} onClick={()=>navigate('profile')}><span className="account-avatar">{user.handle.slice(0,1).toUpperCase()}</span>{user.handle}</button><button onClick={logout}>Sign out</button></> : <button className="primary small" onClick={() => navigate('login')}>Sign in</button>}</div></header>
    <main>{contest&&!selected&&<button className="contest-back-button" onClick={()=>location.assign(route.endsWith('/ranking')?`/contest/${contest.id}`:'/contest')}>{route.endsWith('/ranking')?'← Back to contest':'← Back to contests'}</button>}
      {!selected && page!=='profile' && page!=='submission' && <><div className="intro"><span className="eyebrow">ONLINE JUDGE</span><h1>{contest ? contest.slug : page === 'problems' ? 'Practice problems' : page === 'contests' ? 'Contests' : page === 'admin' ? 'Manage platform' : page === 'login' ? 'Welcome back' : 'Create an account'}</h1>
      <p>{contest ? `${contest.format==='MIXED'?'Coding + MCQ':contest.format} contest · ${new Date(contest.starts_at).toLocaleString()} to ${new Date(contest.ends_at).toLocaleString()}` : page === 'problems' ? 'Build your skills one problem at a time.' : page === 'contests' ? 'Join a contest and track your progress.' : page === 'admin' ? 'Create problems and contests with fixed revisions.' : 'Use your account to enter contests and submit solutions.'}</p></div>
      {message && <div className="message" role="status">{message}</div>}</>}
      {routePending ? <section className="panel empty">Loading…</section>
      : selected ? <SolveWorkspace key={selected.id} problem={selected} contestId={contest?.id??null} canRun={!!user} api={api} onBack={()=>location.assign(contest?`/contest/${contest.id}`:'/problems')}/>
      : contest&&route.endsWith('/ranking') ? <section className="panel contest-ranking"><div className="panel-head"><span>Rankings</span><span>{standings.length} participants</span></div>{standings.length ? <div className="ranking-table-wrap"><table><thead><tr><th>Rank</th><th>Username</th><th>Solved</th><th>Points</th><th>Penalty</th></tr></thead><tbody>{standings.map((row,index)=><tr key={row.handle}><td><span className="rank-number">{index+1}</span></td><td><a className="ranking-user-link" href={`/user/${encodeURIComponent(row.handle)}`} target="_blank" rel="noopener noreferrer">{row.handle} ↗</a></td><td>{row.solved}</td><td>{row.points}</td><td>{row.penalty}</td></tr>)}</tbody></table></div>:<p className="empty">No rankings available yet.</p>}</section>
      : contest ? <section className="panel contest-problem-panel"><div className="panel-head"><span>Problems</span><div className="contest-navigation">{user&&!registrations[contest.id]&&<button className="primary" onClick={()=>void registerContest(contest)}>Register</button>}{registrations[contest.id]&&<span className="registered-label">REGISTERED</span>}<button className="secondary ranking-action" onClick={()=>location.assign(`/contest/${contest.id}/ranking`)}>Ranking</button></div></div>{contestProblems.length ? contestProblems.map(problem => <button className="list-row" key={problem.id} onClick={() => openProblem(problem, contest)}><span className="position">{problem.position}</span><span className="contest-problem-copy"><strong>{title(problem.slug)}</strong><small>{problem.question_type==='MCQ'?`MCQ · ${problem.category||'General'}`:'Coding'} · {problem.points} points</small></span><span className="open-arrow">Open →</span></button>) : <p className="empty">{registrations[contest.id]?'You are registered. Contest problems are available when it starts.':user?'Register to enter this contest and view its problems.':'Sign in and register to view contest problems.'}</p>}</section>
      : page === 'problems' ? <section className="panel problem-catalog">
        <div className="problem-catalog-intro"><div><span className="admin-kicker">PRACTICE LIBRARY</span><h2>Find your next challenge</h2><p>Browse public questions, search by topic, and open a problem to get started.</p></div><span className="catalog-total">{publicLoading?'…':`${problems.length} questions`}</span></div>
        <div className="problem-section-tabs" role="tablist" aria-label="Question type"><button className={problemSection==='CODING'?'active':''} onClick={()=>{setProblemSection('CODING');setProblemCategory('ALL');}}>Coding <span>{problems.filter(problem=>(problem.question_type||'CODING')==='CODING').length}</span></button><button className={problemSection==='MCQ'?'active':''} onClick={()=>{setProblemSection('MCQ');setProblemCategory('ALL');}}>MCQ <span>{problems.filter(problem=>problem.question_type==='MCQ').length}</span></button></div>
        <div className="problem-tools"><label className="problem-search"><span aria-hidden="true">⌕</span><input aria-label="Search questions" value={problemQuery} onChange={event=>setProblemQuery(event.target.value)} placeholder={`Search ${problemSection==='MCQ'?'MCQs':'coding problems'}…`}/></label><label className="problem-filter"><span>Category</span><select aria-label="Filter by category" value={problemCategory} onChange={event=>setProblemCategory(event.target.value)}><option value="ALL">All categories</option>{categories.map(category=><option key={category} value={category}>{category.replaceAll('-',' ')}</option>)}</select></label></div>
        <div className="panel-head"><span>{problemSection==='CODING'?'DSA coding problems':'Multiple-choice questions'}</span><span>{publicLoading?'Loading…':`${matchingProblems.length} of ${sectionProblems.length} shown`}</span></div>
        {publicLoading?<p className="empty">Loading problems…</p>:matchingProblems.length ? <div className="problem-list">{matchingProblems.map(problem=>{const index=sectionProblems.findIndex(item=>item.id===problem.id);return <button className="problem-card-row" key={problem.id} onClick={()=>openProblem(problem)}><span className="problem-index">{String(index+1).padStart(2,'0')}</span><span className="problem-row-copy"><strong>{title(problem.slug)}</strong><small>{summary(problem.statement_md)||'Open this question to view its details.'}</small></span><span className="problem-tags"><span className="problem-tag">{problemSection==='MCQ'?(problem.category||'MCQ'):(problem.difficulty||'MEDIUM')}</span>{problemSection==='CODING'&&<span className="problem-tag muted">{problem.category||'DSA'}</span>}</span><span className="open-arrow">Open <b aria-hidden="true">→</b></span></button>;})}</div> : <div className="problem-empty"><span>⌕</span><strong>{sectionProblems.length?'No questions match those filters':'No public questions yet'}</strong><p>{sectionProblems.length?'Try another search term or choose a different category.':'New questions will appear here as they are published.'}</p>{(problemQuery||problemCategory!=='ALL')&&<button className="secondary" onClick={()=>{setProblemQuery('');setProblemCategory('ALL');}}>Clear filters</button>}</div>}
      </section>
      : page === 'contests' ? <div className="cards">{contests.length ? contests.map(value => {const registered=registrations[value.id]===true;const live=Date.now()>=new Date(value.starts_at).getTime()&&Date.now()<new Date(value.ends_at).getTime();return <section className={'panel contest-card '+(registered?'registered':live?'live':'')} key={value.id}><div className="contest-status-line"><span className="pill">{value.format==='MIXED'?'CODING + MCQ':value.format}</span>{live&&<span className="live-label">LIVE</span>}{registered&&<span className="registered-label">REGISTERED</span>}</div><h2>{value.slug}</h2><p>{new Date(value.starts_at).toLocaleString()}<br/>Ends {new Date(value.ends_at).toLocaleString()}</p><div className="card-foot"><button className="secondary" onClick={() => openContest(value)}>Details</button>{user&&(registered?<button className="primary" onClick={()=>openContest(value)}>Enter</button>:<button className="primary" onClick={()=>void registerContest(value)}>Register</button>)}{!user&&<button className="primary" onClick={()=>navigate('login')}>Sign in to register</button>}</div></section>;}) : <section className="panel empty">No scheduled contests yet.</section>}</div>
      : page === 'profile' ? <ProfilePage handle={route.slice('/user/'.length)} api={api}/>
      : page === 'submission' ? <SubmissionPage id={route.slice('/submission_id/'.length)} api={api}/>
      : page === 'admin' && user ? <AdminPortal api={api} roles={user.roles} onChanged={loadPublic}/>
      : page === 'admin' ? <section className="panel auth-panel"><h2>Admin sign in</h2><p>Sign in with an administrator account to open the portal.</p><button className="primary" onClick={()=>navigate('login')}>Sign in</button></section>
      : <section className="panel auth-panel"><h2>{page === 'login' ? 'Sign in' : 'Create account'}</h2><form onSubmit={event => { event.preventDefault(); void authenticate(page as 'login' | 'register'); }}>{page === 'register' && <label>Handle<input required minLength={3} value={credentials.handle} onChange={event => setCredentials({ ...credentials, handle: event.target.value })}/></label>}<label>Email<input required type="email" value={credentials.email} onChange={event => setCredentials({ ...credentials, email: event.target.value })}/></label><label>Password<input required type="password" minLength={page === 'register' ? 12 : 1} value={credentials.password} onChange={event => setCredentials({ ...credentials, password: event.target.value })}/></label><button className="primary" disabled={loading}>{page === 'login' ? 'Sign in' : 'Create account'}</button></form><button className="link" onClick={() => navigate(page === 'login' ? 'register' : 'login')}>{page === 'login' ? 'New here? Create an account' : 'Already have an account? Sign in'}</button></section>}
    </main><footer>Bhantar Judge · Self hosted contest platform</footer></div>;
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
  const [item,setItem]=useState<(Submission&{handle:string;problem_slug:string})|null>(null);
  const [error,setError]=useState('');
  useEffect(()=>{ void api(`/users/by-submission/${encodeURIComponent(id)}`).then(setItem).catch((reason:unknown)=>setError(String(reason))); },[id]);
  if (error) return <section className="panel empty">{error}</section>;
  if (!item) return <section className="panel empty">Loading submission…</section>;
  const language=item.language_profile==='python3'?python():item.language_profile==='java21'?java():cpp();
  return <article className="submission-page panel"><a className="submission-back" href={`/user/${encodeURIComponent(item.handle)}`}>← {item.handle}'s submissions</a><h1>Submission details</h1><div className="submission-facts"><div><span>Problem</span><a href={`/problems/${encodeURIComponent(item.problem_slug)}`}>{title(item.problem_slug)} ↗</a></div><div><span>Submitted</span><strong>{new Date(item.submitted_at).toLocaleString()}</strong></div><div><span>Language</span><strong>{item.language_profile}</strong></div><div><span>Result</span><strong className={item.verdict==='ACCEPTED'?'good':item.verdict?'bad':'waiting'}>{displayVerdict(item.verdict)}</strong></div></div>{item.verdict==='WRONG_ANSWER'&&item.failed_test_case!=null&&<div className="failed-test-case public-failed-case"><strong>Wrong Answer</strong><span>Failed on test case {item.failed_test_case}</span></div>}<div className="submission-code-title"><strong>Submitted code</strong>{item.passed_tests!=null&&<span>{item.passed_tests} / {item.total_tests} test cases passed</span>}</div><CodeMirror value={item.source_code||''} theme={oneDark} extensions={[language]} editable={false} basicSetup={{lineNumbers:true,foldGutter:false}}/></article>;
}

createRoot(document.getElementById('root')!).render(<React.StrictMode><App/></React.StrictMode>);
