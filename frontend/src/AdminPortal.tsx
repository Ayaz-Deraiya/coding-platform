import { useEffect, useRef, useState } from 'react';
import PrivateContestManager from './PrivateContestManager';
import RepositoryAuthor from './RepositoryAuthor';
import AiSettings from './AiSettings';
import InterviewManagement from './InterviewManagement';
import PlatformDashboard from './PlatformDashboard';
import SubscriptionPanel, { SubscriptionSummary } from './SubscriptionPanel';

type AdminApi = <T=any>(path: string, options?: RequestInit) => Promise<T>;
type Problem = { id: string; slug: string; statement_md: string; question_type: 'CODING'|'MCQ'|'REPOSITORY'; category: string; difficulty: string; visibility: string; status: string; ai_enabled?:boolean };
type ProblemDetail = Problem & { mcq_options: string; correct_options: string; mcq_multiple: boolean; bundle_id: string | null;topic_tags:string;explanation:string;starter_code:string;limits_json:string;positive_marks:number;negative_marks:number;partial_scoring:boolean };
type Contest = { id: string; slug: string; status: string; starts_at: string; ends_at: string; format: string; problem_count: number };
type ContestResult = {handle:string;registration_status:string;attempt_status:string;attempt_id:string|null;completed_at:string|null;solved:number;points:number;penalty:number;camera_confidence_score:number|null};
type MonitoringDetail = {events:{id:string;event_type:string;started_at:string;ended_at:string;duration_ms:number;confidence:number|null;image_quality:number|null;reason:string|null}[];metrics:{id:string;reported_at:string;score:number|null;monitored_ms:number;unmonitored_ms:number}[];photos:{id:string;kind:string;created_at:string;expires_at:string}[]};
type ContestProblemFilter='ALL'|'CODING'|'MCQ'|'AI_ASSISTED'|'REPOSITORY';
type AdminSection='question'|'contest'|'users'|'private'|'repository'|'ai'|'dashboard'|'subscription'|'subscriptions'|'interviews';
type ManagedUser = { id: string; handle: string; email: string; status: string; super_admin: boolean; contest_maker: boolean };
const MCQ_CATEGORIES = ['APTITUDE','OOPS','CN','HLD','LLD','OS','DBMS','SQL','NETWORKING','DATA-STRUCTURES','ALGORITHMS','WEB-DEVELOPMENT','CLOUD-COMPUTING','CYBERSECURITY','QUANTITATIVE-APTITUDE','LOGICAL-REASONING','VERBAL-ABILITY','OTHER'];
const title = (slug: string) => slug.split('-').map(word => word[0]?.toUpperCase() + word.slice(1)).join(' ');
const API_ROOT=(import.meta.env.VITE_API_URL||'/api/v1').replace(/\/+$/,'');
const ADMIN_SECTION_PATHS:Partial<Record<AdminSection,string>>={
  dashboard:'/admin/dashboard',question:'/admin/questions',contest:'/admin/contests',
  private:'/admin/private-contests',repository:'/admin/code-debugging',users:'/admin/users',
  ai:'/admin/ai-usage',subscriptions:'/admin/subscriptions',interviews:'/admin/interviews'
};
const MAKER_SECTION_PATHS:Partial<Record<AdminSection,string>>={question:'/workspace',interviews:'/workspace/interviews'};
const ADMIN_PATH_SECTIONS:Record<string,AdminSection>={
  '/admin':'dashboard','/admin/dashboard':'dashboard','/admin/questions':'question',
  '/admin/contests':'contest','/admin/private-contests':'private',
  '/admin/code-debugging':'repository','/admin/users':'users',
  '/admin/ai-usage':'ai','/admin/subscriptions':'subscriptions','/admin/interviews':'interviews',
  '/workspace':'question','/workspace/interviews':'interviews'
};

function sectionAtLocation():AdminSection|null {
  const query=new URLSearchParams(location.search);
  if(query.has('evaluate'))return 'contest';
  if(query.has('analytics'))return 'private';
  return ADMIN_PATH_SECTIONS[location.pathname]||null;
}

function initialAdminSection(maker:boolean):AdminSection {
  if(maker&&new URLSearchParams(location.search).has('analytics'))return 'private';
  if(maker)return sectionAtLocation()||'question';
  return sectionAtLocation()||'dashboard';
}

const STARTER_STATEMENT = `## Problem

Describe the problem here.

## Input

Describe the input format.

## Output

Describe the expected output.

## Examples
### Example 1
Input: \`...\`
Output: \`...\`

### Example 2
Input: \`...\`
Output: \`...\`

## Constraints

Add the input limits here.
`;

const STARTER_MCQ_QUESTION = '';

export default function AdminPortal({ api, roles, onChanged, maker = false }: { api: AdminApi; roles: string[]; onChanged: () => void; maker?: boolean }) {
  const canAuthor = roles.includes(maker?'PERSONAL_CONTEST_MAKER':'SUPER_ADMIN');
  const canManageContests = !maker && roles.includes('SUPER_ADMIN');
  const canManageSubscriptions=roles.includes('SUPER_ADMIN');
  const questionRoot = maker?'/question-bank':'/problems';
  const bundleRoot = maker?'/question-bank/test-bundles':'/admin/test-bundles';
  const [problems, setProblems] = useState<Problem[]>([]);
  const [problemOffset, setProblemOffset] = useState(0);
  const [editing, setEditing] = useState<ProblemDetail|null>(null);
  const [contests, setContests] = useState<Contest[]>([]);
  const [resultsContest,setResultsContest]=useState<Contest|null>(null);
  const [contestResults,setContestResults]=useState<ContestResult[]>([]);
  const [resultsLoading,setResultsLoading]=useState(false);
  const [resultsNotice,setResultsNotice]=useState('');
  const resultsRequest=useRef(0);
  const [monitoringResult,setMonitoringResult]=useState<ContestResult|null>(null);
  const [monitoringDetail,setMonitoringDetail]=useState<MonitoringDetail|null>(null);
  const [monitoringLoading,setMonitoringLoading]=useState(false);
  const [monitoringNotice,setMonitoringNotice]=useState('');
  const [evidence,setEvidence]=useState<Record<string,string>>({});
  const monitoringRequest=useRef(0);
  const [section, setSection] = useState<AdminSection>(()=>initialAdminSection(maker));
  const [repositoryEditing,setRepositoryEditing]=useState<string|null>(null);
  const [managedUsers, setManagedUsers] = useState<ManagedUser[]>([]);
  const [userOffset, setUserOffset] = useState(0);
  const [activeSeats,setActiveSeats] = useState<number|null>(null);
  const [questionType, setQuestionType] = useState<'CODING'|'MCQ'>('CODING');
  const [category, setCategory] = useState('DSA');
  const [difficulty, setDifficulty] = useState('MEDIUM');
  const [tags,setTags]=useState('');
  const [explanation,setExplanation]=useState('');
  const [positiveMarks,setPositiveMarks]=useState(100);
  const [negativeMarks,setNegativeMarks]=useState(0);
  const [timeLimit,setTimeLimit]=useState(5000);
  const [memoryLimit,setMemoryLimit]=useState(512);
  const [partial,setPartial]=useState(false);
  const [starterLanguage,setStarterLanguage]=useState('python3');
  const [starterCode,setStarterCode]=useState<Record<string,string>>({});
  const [visibility, setVisibility] = useState(maker?'PRIVATE':'PUBLIC');
  const [mcqOptions, setMcqOptions] = useState(['','','','']);
  const [correctOptions, setCorrectOptions] = useState<number[]>([]);
  const [multipleCorrect, setMultipleCorrect] = useState(false);
  const [slug, setSlug] = useState('');
  const [statement, setStatement] = useState(STARTER_STATEMENT);
  const [mcqQuestion, setMcqQuestion] = useState(STARTER_MCQ_QUESTION);
  const [zip, setZip] = useState<File | null>(null);
  const [problemDraftId, setProblemDraftId] = useState('');
  const [bundleId, setBundleId] = useState('');
  const [contestSlug, setContestSlug] = useState('');
  const [startsAt, setStartsAt] = useState('');
  const [endsAt, setEndsAt] = useState('');
  const [format, setFormat] = useState('ICPC');
  const [contestDraftId, setContestDraftId] = useState('');
  const [selectedProblems, setSelectedProblems] = useState<string[]>([]);
  const [optionalProblems,setOptionalProblems]=useState<Record<string,boolean>>({});
  const [boundProblems, setBoundProblems] = useState<string[]>([]);
  const [contestProblemSearch,setContestProblemSearch]=useState('');
  const [contestProblemFilter,setContestProblemFilter]=useState<ContestProblemFilter>('ALL');
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);
  const [userSearch,setUserSearch]=useState('');
  const userSearchRequest=useRef(0);
  const [workspaceSubscriptionActive,setWorkspaceSubscriptionActive]=useState(false);
  const [workspaceSubscriptionChecked,setWorkspaceSubscriptionChecked]=useState(false);
  const canManageWorkspace=!maker||workspaceSubscriptionActive;

  function navigateSection(next:AdminSection) {
    setSection(next);
    const path=(maker?MAKER_SECTION_PATHS:ADMIN_SECTION_PATHS)[next];
    if(path&&location.pathname!==path)history.pushState({},'',path);
  }

  useEffect(()=>{
    const syncSection=()=>{
      const current=sectionAtLocation();
      if(current)setSection(current);
      else location.reload();
    };
    window.addEventListener('popstate',syncSection);
    return()=>window.removeEventListener('popstate',syncSection);
  },[maker]);

  async function refresh() {
    if(canAuthor)setProblems(await api(maker?`/question-bank?offset=${problemOffset}&limit=25`:'/problems/admin') as Problem[]);
    if (canManageContests) setContests(await api('/contests/admin') as Contest[]);
  }

  async function loadContestResults(contest:Contest) {
    const request=++resultsRequest.current;
    setResultsContest(contest);
    setContestResults([]);
    setResultsLoading(true);
    setResultsNotice('');
    try {
      const rows=await api(`/admin/contests/${contest.id}/results`) as ContestResult[];
      if(request===resultsRequest.current)setContestResults(rows);
    } catch(error) {
      if(request===resultsRequest.current)setResultsNotice(error instanceof Error?error.message:String(error));
    } finally {
      if(request===resultsRequest.current)setResultsLoading(false);
    }
  }

  function closeContestResults() {
    resultsRequest.current++;
    monitoringRequest.current++;
    setResultsContest(null);
    setContestResults([]);
    setResultsNotice('');
    setResultsLoading(false);
    setMonitoringResult(null);
    setMonitoringDetail(null);
    setMonitoringNotice('');
    setEvidence({});
  }

  async function loadMonitoring(result:ContestResult) {
    if(!resultsContest||!result.attempt_id)return;
    const request=++monitoringRequest.current;
    setMonitoringResult(result);
    setMonitoringDetail(null);
    setMonitoringNotice('');
    setEvidence({});
    setMonitoringLoading(true);
    try {
      const detail=await api(`/admin/contests/${resultsContest.id}/results/${result.attempt_id}/monitoring`) as MonitoringDetail;
      if(request===monitoringRequest.current)setMonitoringDetail(detail);
    } catch(error) {
      if(request===monitoringRequest.current)setMonitoringNotice(error instanceof Error?error.message:String(error));
    } finally {
      if(request===monitoringRequest.current)setMonitoringLoading(false);
    }
  }

  async function viewEvidence(photoId:string) {
    try {
      const result=await api(`/proctoring/photos/${photoId}/view-link`,{method:'POST',body:JSON.stringify({purpose:'Public contest monitoring review'})});
      setEvidence(current=>({...current,[photoId]:API_ROOT+result.path}));
    } catch(error) {
      setMonitoringNotice(error instanceof Error?error.message:String(error));
    }
  }

  useEffect(() => {
    if(!canAuthor&&!canManageContests){setNotice('Refreshing administrator access…');void api('/auth/refresh',{method:'POST'}).catch((error:unknown)=>setNotice(String(error)));return;}
    void refresh().catch((error: unknown) => setNotice(String(error)));
  }, [canAuthor,canManageContests,problemOffset]);
  useEffect(()=>{
    const target=new URLSearchParams(location.search).get('evaluate');
    const contest=target?contests.find(item=>item.id===target):undefined;
    if(canManageContests&&contest&&resultsContest?.id!==contest.id)void loadContestResults(contest);
  },[canManageContests,contests,resultsContest]);

  async function loadManagedUsers(offset: number,search=userSearch) {
    const request=++userSearchRequest.current;
    const params=new URLSearchParams({offset:String(offset),limit:'25'});
    if(search.trim())params.set('q',search.trim());
    const rows=await api(`/admin/users?${params.toString()}`) as ManagedUser[];
    if(request!==userSearchRequest.current)return;
    setManagedUsers(rows);
    setUserOffset(offset);
    const seats=await api('/admin/settings/active-contestants');
    if(request===userSearchRequest.current)setActiveSeats(seats.active);
  }

  async function downloadManagedUsersCsv() {
    setNotice('');
    setBusy(true);
    try {
      const search=userSearch.trim();
      const query=search?`?q=${encodeURIComponent(search)}`:'';
      const file=await api<Blob>(`/admin/users/export.csv${query}`,{headers:{Accept:'text/csv'}});
      const url=URL.createObjectURL(file);
      const link=document.createElement('a');
      link.href=url;
      link.download='users.csv';
      document.body.append(link);
      link.click();
      link.remove();
      window.setTimeout(()=>URL.revokeObjectURL(url),1000);
      setNotice('User CSV downloaded.');
    } catch(error) {
      setNotice(error instanceof Error?error.message:String(error));
    } finally {
      setBusy(false);
    }
  }

  useEffect(()=>{
    if(!canAuthor||maker||section!=='users')return;
    const timer=window.setTimeout(()=>{
      setBusy(true);
      setNotice('');
      void loadManagedUsers(0,userSearch).catch(error=>setNotice(error instanceof Error?error.message:String(error))).finally(()=>setBusy(false));
    },250);
    return()=>window.clearTimeout(timer);
  },[canAuthor,maker,section,userSearch]);

  async function changeUser(user: ManagedUser, action: 'status', enabled: boolean) {
    await api(`/admin/users/${user.id}/${action}`, { method: 'PUT', body: JSON.stringify({ enabled }) });
    await loadManagedUsers(userOffset);
    setNotice(`Updated ${user.handle}.`);
  }

  async function runAction(work: () => Promise<void>) {
    setBusy(true);
    setNotice('');
    try {
      await work();
      onChanged();
      await refresh();
    } catch (error) {
      setNotice(error instanceof Error ? error.message : String(error));
    } finally {
      setBusy(false);
    }
  }

  async function createAndPublishProblem() {
    const questionStatement = questionType === 'MCQ'
      ? `## Question\n\n${mcqQuestion.trim()}`
      : statement;
    if (!slug.trim() || !(questionType==='MCQ'?mcqQuestion.trim():statement.trim())) throw new Error('Enter a question slug and question content.');
    if (questionType==='CODING' && !zip && !bundleId) throw new Error('Choose a ZIP containing input/ and output/.');
    if (questionType==='MCQ' && (mcqOptions.length<2 || mcqOptions.some(option=>!option.trim()) || !correctOptions.length
      || (!multipleCorrect && correctOptions.length!==1))) throw new Error('Complete all MCQ options and mark the correct answer.');
    let currentBundle = bundleId;
    if (questionType==='CODING' && zip) {
      const form = new FormData();
      form.append('file', zip);
      const bundle = await api(`${bundleRoot}/zip`, { method: 'POST', body: form });
      currentBundle = bundle.id;
      setBundleId(currentBundle);
      setZip(null);
    }
    const body = JSON.stringify({ slug: slug.trim(), statementMd: questionStatement, questionType, category: questionType==='CODING'?'DSA':category,
      difficulty, visibility:maker?'PRIVATE':visibility, mcqOptions:questionType==='MCQ'?mcqOptions:[],
      correctOptions:questionType==='MCQ'?correctOptions:[], multipleCorrect, bundleId:questionType==='CODING'?currentBundle:null,
      topicTags:tags.split(',').map(tag=>tag.trim()).filter(Boolean),explanation,positiveMarks,negativeMarks:questionType==='MCQ'?negativeMarks:0,starterCode:questionType==='CODING'?starterCode:{},timeLimitMs:timeLimit,memoryLimitMiB:memoryLimit,partialScoring:questionType==='CODING'&&partial });
    let currentDraft = editing?.id || problemDraftId;
    if (currentDraft) await api(`${questionRoot}/${currentDraft}`, { method: 'PUT', body });
    else {
      const draft = await api(questionRoot, { method: 'POST', body });
      currentDraft = draft.id;
      setProblemDraftId(currentDraft);
    }
    await api(`${questionRoot}/${currentDraft}/publish`, { method: 'POST' });
    setNotice(`${editing?'Updated':'Published'} ${slug.trim()}.`);
    clearQuestion();
  }

  function clearQuestion() {
    setEditing(null);
    setProblemDraftId('');
    setBundleId('');
    setSlug('');
    setStatement(STARTER_STATEMENT);
    setMcqQuestion(STARTER_MCQ_QUESTION);
    setZip(null);
    setCorrectOptions([]);
    setMcqOptions(['','','','']);
    setTags('');setExplanation('');setPositiveMarks(100);setNegativeMarks(0);setTimeLimit(5000);setMemoryLimit(512);setPartial(false);setStarterCode({});
  }

  async function editQuestion(problem: Problem) {
    if(problem.question_type==='REPOSITORY'){setRepositoryEditing(problem.id);navigateSection('repository');return;}
    const detail:ProblemDetail = await api(maker?`${questionRoot}/${problem.id}`:`/problems/admin/${problem.id}`);
    if(detail.question_type==='REPOSITORY')throw new Error('Open this question in the repository editor.');
    setEditing(detail);
    setProblemDraftId('');
    setSlug(detail.slug);
    setQuestionType(detail.question_type);
    setCategory(detail.category);
    setDifficulty(detail.difficulty);
    setVisibility(detail.visibility);
    setStatement(detail.statement_md);
    setMcqQuestion(detail.statement_md.replace(/^##\s+Question\s*/,''));
    setMcqOptions(detail.question_type==='MCQ'?JSON.parse(detail.mcq_options):['','','','']);
    setCorrectOptions(JSON.parse(detail.correct_options));
    setMultipleCorrect(detail.mcq_multiple);
    setBundleId(detail.bundle_id||'');
    setTags(JSON.parse(detail.topic_tags||'[]').join(', '));setExplanation(detail.explanation||'');setPositiveMarks(detail.positive_marks??100);setNegativeMarks(detail.negative_marks??0);setPartial(detail.partial_scoring);setStarterCode(JSON.parse(detail.starter_code||'{}'));const limits=JSON.parse(detail.limits_json||'{}');setTimeLimit(limits.timeLimitMs||5000);setMemoryLimit(limits.memoryLimitMiB||512);
    setZip(null);
  }

  function attachQuestionImage(file:File|null){
    if(!file)return;
    if(!['image/png','image/jpeg'].includes(file.type)||file.size>100000){setNotice('Use a PNG or JPEG image under 100 KB.');return;}
    const reader=new FileReader();reader.onload=()=>{if(typeof reader.result==='string'){const image=`\n\n![Question image](${reader.result})\n`;if(questionType==='MCQ')setMcqQuestion(value=>value+image);else setStatement(value=>value+image);}};reader.readAsDataURL(file);
  }

  async function removeQuestion(problem: Problem) {
    if (!window.confirm(`Remove "${problem.slug}" from the question bank?`)) return;
    await runAction(async()=>{
      await api(`${questionRoot}/${problem.id}`, { method: 'DELETE' });
      if (editing?.id===problem.id) clearQuestion();
      setNotice(`Removed ${problem.slug}.`);
    });
  }

  async function createContestDraft() {
    if (!contestSlug.trim() || !startsAt || !endsAt) throw new Error('Enter a contest slug, start time, and end time.');
    const created = await api('/contests', {
      method: 'POST',
      body: JSON.stringify({
        slug: contestSlug.trim(),
        startsAt: new Date(startsAt).toISOString(),
        endsAt: new Date(endsAt).toISOString(),
        format
      })
    });
    setContestDraftId(created.id);
    setBoundProblems([]);
    setNotice(`Contest draft created: ${created.id}`);
    await refresh();
  }

  async function addContestProblems() {
    if (!contestDraftId) throw new Error('Create a contest draft first.');
    if (!selectedProblems.length) throw new Error('Select at least one published problem.');
    const remaining = selectedProblems.filter(id => !boundProblems.includes(id));
    let position = boundProblems.length;
    for (const id of remaining) {
      await api(`/contests/${contestDraftId}/problems`, {
        method: 'POST',
        body: JSON.stringify({ problemId: id, position: ++position, points: 100, isOptional: optionalProblems[id]===true })
      });
      setBoundProblems(ids => [...ids, id]);
    }
    setSelectedProblems([]);
    setNotice('Selected problems added to the contest draft.');
    await refresh();
  }

  function moveSelectedProblem(id:string,direction:-1|1) {
    setSelectedProblems(current=>{
      const index=current.indexOf(id),target=index+direction;
      if(index<0||target<0||target>=current.length)return current;
      const next=[...current];[next[index],next[target]]=[next[target],next[index]];return next;
    });
  }

  async function scheduleContest() {
    if (!contestDraftId || !boundProblems.length) throw new Error('Create a contest draft and add at least one problem first.');
    await api(`/contests/${contestDraftId}/schedule`, { method: 'POST' });
    setNotice('Contest scheduled.');
    setContestDraftId('');
    setContestSlug('');
    setSelectedProblems([]);
    setBoundProblems([]);
  }

  async function deleteContest(contest: Contest) {
    const confirmed = window.confirm(`Permanently remove "${contest.slug}"? Registrations and standings will be removed, while linked submissions remain in user history.`);
    if (!confirmed) return;
    await runAction(async () => {
      await api(`/contests/${contest.id}`, { method: 'DELETE' });
      setNotice(`Removed contest "${contest.slug}".`);
    });
  }

  const normalizedContestProblemSearch=contestProblemSearch.trim().toLowerCase();
  const availableProblems=problems.filter(problem=>problem.status==='PUBLISHED'&&problem.visibility==='PUBLIC'
    && (format==='MIXED'||(format==='MCQ'?problem.question_type==='MCQ':problem.question_type!=='MCQ'))
    && (contestProblemFilter==='ALL'||contestProblemFilter==='CODING'&&problem.question_type==='CODING'
      ||contestProblemFilter==='MCQ'&&problem.question_type==='MCQ'
      ||contestProblemFilter==='AI_ASSISTED'&&problem.question_type==='REPOSITORY'&&problem.ai_enabled
      ||contestProblemFilter==='REPOSITORY'&&problem.question_type==='REPOSITORY'&&!problem.ai_enabled)
    && (!normalizedContestProblemSearch||`${problem.slug} ${problem.category} ${problem.difficulty} ${problem.question_type}`.toLowerCase().includes(normalizedContestProblemSearch)));
  return <div className="admin-portal">
    {notice && <div className="message" role="status">{notice}</div>}
    {!canAuthor&&!canManageContests&&<section className="panel admin-card"><h2>Administrator access required</h2><p className="admin-help">The saved session does not have author or contest administrator permissions. If this account was just promoted, refresh the page; otherwise sign in with an administrator account.</p><button className="secondary" onClick={()=>location.assign('/login')}>Sign in again</button></section>}
    {maker&&canAuthor&&<SubscriptionSummary api={api} onEntitlementChange={active=>{setWorkspaceSubscriptionActive(active);setWorkspaceSubscriptionChecked(true);}}/>}
    {maker&&canAuthor&&!canManageWorkspace&&section!=='subscription'&&<section className="workspace-subscription-notice" role="status"><div><strong>{workspaceSubscriptionChecked?'Workspace changes are unavailable':'Checking workspace access'}</strong><p>{workspaceSubscriptionChecked?'Your workspace remains available for viewing, but creating or changing content requires an active subscription.':'Your subscription access is being checked.'}</p></div>{workspaceSubscriptionChecked&&<a href="/pricing">View plans</a>}</section>}
    <div className="admin-sections" role="tablist" aria-label="Admin sections">
      {canAuthor&&!maker&&<button className={section==='dashboard'?'active':''} onClick={()=>navigateSection('dashboard')}>Dashboard</button>}
      {canAuthor&&<button className={section==='question'?'active':''} onClick={()=>navigateSection('question')}>{maker?'My question bank':'Publish a question'}</button>}
      {canManageContests&&<button className={section==='contest'?'active':''} onClick={()=>navigateSection('contest')}>Publish a contest</button>}
      {canAuthor&&<button className={section==='private'?'active':''} onClick={()=>navigateSection('private')}>{maker?'My contests':'Private contests'}</button>}
      {canAuthor&&<button className={section==='repository'?'active':''} onClick={()=>{setRepositoryEditing(null);navigateSection('repository');}}>Code debugging question</button>}
      {canAuthor&&!maker&&<button className={section==='users'?'active':''} onClick={()=>navigateSection('users')}>User management</button>}
      {canAuthor&&!maker&&<button className={section==='ai'?'active':''} onClick={()=>navigateSection('ai')}>AI settings and usage</button>}
      {canAuthor&&<button className={section==='interviews'?'active':''} onClick={()=>navigateSection('interviews')}>AI interviews</button>}
      {maker&&<button className={section==='subscription'?'active':''} onClick={()=>navigateSection('subscription')}>Subscription</button>}
      {canManageSubscriptions&&<button className={section==='subscriptions'?'active':''} onClick={()=>navigateSection('subscriptions')}>Subscriptions</button>}
    </div>
    {maker&&section==='subscription'&&<SubscriptionPanel api={api}/>}
    {canManageSubscriptions&&section==='subscriptions'&&<SubscriptionPanel api={api} admin/>}
    {canAuthor&&section==='private'&&<PrivateContestManager api={api} maker={maker} canManage={canManageWorkspace}/>}
    {canAuthor&&section==='repository'&&canManageWorkspace&&<RepositoryAuthor key={repositoryEditing||'new'} api={api} maker={maker} editing={repositoryEditing} onSaved={()=>{navigateSection('question');void refresh();onChanged();}}/>}
    {canAuthor&&!maker&&section==='ai'&&<AiSettings api={api}/>}
    {canAuthor&&section==='interviews'&&<InterviewManagement api={api} createEnabled={!maker||canManageWorkspace}/>}
    {canAuthor&&!maker&&section==='dashboard'&&<PlatformDashboard api={api}/>}
    <div className="admin-grid">
      {canAuthor && canManageWorkspace && section==='question' && <section className="panel admin-card">
        <div className="admin-card-heading"><div><span className="admin-kicker">QUESTION BUILDER</span><h2>{editing?'Edit question':maker?'Create private question':'Publish a question'}</h2></div><span className="admin-step">01 / 01</span></div>
        <p className="admin-help">Choose a question format first. The form adapts to include only the fields that format needs.</p>
        <label>Question type<select value={questionType} disabled={!!editing||!!problemDraftId} onChange={event=>setQuestionType(event.target.value as 'CODING'|'MCQ')}><option value="CODING">Coding · DSA</option><option value="MCQ">Multiple choice</option></select></label>
        {questionType==='CODING' ? <>
          <div className="admin-field-row">
            <label>Category<input value="Data structures & algorithms" readOnly/></label>
            <label>Difficulty<select value={difficulty} onChange={event=>setDifficulty(event.target.value)}><option value="EASY">Easy</option><option value="MEDIUM">Medium</option><option value="HARD">Hard</option></select></label>
          </div>
        </> : <>
          <label>MCQ category<select value={category} onChange={event=>setCategory(event.target.value)}>{MCQ_CATEGORIES.map(value=><option key={value} value={value}>{value.replaceAll('-',' ')}</option>)}</select></label>
          <label>Difficulty<select value={difficulty} onChange={event=>setDifficulty(event.target.value)}><option value="EASY">Easy</option><option value="MEDIUM">Medium</option><option value="HARD">Hard</option></select></label>
          <label>Question prompt<textarea className="mcq-question-editor" value={mcqQuestion} onChange={event=>setMcqQuestion(event.target.value)} placeholder="Write the question for candidates. You can include multiple lines, code, or formulas." rows={5}/></label>
          <div className="admin-mcq-settings">
            <label>Answer type<select value={multipleCorrect?'MULTIPLE':'SINGLE'} onChange={event=>{const multiple=event.target.value==='MULTIPLE';setMultipleCorrect(multiple);if(!multiple)setCorrectOptions(current=>current.slice(0,1));}}><option value="SINGLE">One correct answer</option><option value="MULTIPLE">Multiple correct answers</option></select></label>
            <label>Number of options<select value={mcqOptions.length} onChange={event=>{const count=Number(event.target.value);setMcqOptions(current=>Array.from({length:count},(_,index)=>current[index]||''));setCorrectOptions(current=>current.filter(index=>index<count));}}>{Array.from({length:9},(_,index)=>index+2).map(count=><option key={count} value={count}>{count} options</option>)}</select></label>
          </div>
          <div className="mcq-admin-options"><div><strong>Answer choices</strong><p className="admin-help">Mark {multipleCorrect?'every':'the'} correct option{multipleCorrect?'s':''} below.</p></div>{mcqOptions.map((option,index)=><div className="mcq-admin-option" key={index}><span className="mcq-admin-letter">{String.fromCharCode(65+index)}</span><input aria-label={`Option ${index+1}`} value={option} onChange={event=>setMcqOptions(current=>current.map((value,item)=>item===index?event.target.value:value))} placeholder={`Enter option ${String.fromCharCode(65+index)}`}/><label className="correct-option"><input type={multipleCorrect?'checkbox':'radio'} name="mcq-correct" checked={correctOptions.includes(index)} onChange={()=>setCorrectOptions(current=>multipleCorrect?(current.includes(index)?current.filter(value=>value!==index):[...current,index]):[index])}/><span>Correct</span></label></div>)}</div>
        </>}
        <label>Problem slug<input value={slug} disabled={!!editing||!!problemDraftId} onChange={event => setSlug(event.target.value)} placeholder="two-sum"/></label>
        <label>Topic tags (comma separated)<input value={tags} onChange={event=>setTags(event.target.value)} placeholder="arrays, dynamic programming"/></label>
        <div className="admin-field-row"><label>Positive marks<input type="number" min="0" value={positiveMarks} onChange={event=>setPositiveMarks(Number(event.target.value))}/></label>{questionType==='MCQ'&&<label>Negative marks for incorrect answer<input type="number" min="0" value={negativeMarks} onChange={event=>setNegativeMarks(Number(event.target.value))}/></label>}</div>
        {questionType==='MCQ'&&<label>Explanation after result release<textarea rows={3} value={explanation} onChange={event=>setExplanation(event.target.value)}/></label>}
        {questionType==='CODING'&&<label>Problem statement<textarea className="admin-statement" value={statement} onChange={event => setStatement(event.target.value)}/><span className="admin-help">Use the template headings for the problem, input, output, examples, and constraints.</span></label>}
        <label>Optional question image<input type="file" accept="image/png,image/jpeg" onChange={event=>attachQuestionImage(event.target.files?.[0]||null)}/></label>
        {questionType==='CODING'&&<><div className="admin-field-row"><label>Execution time limit (ms)<input type="number" min="100" max="15000" value={timeLimit} onChange={event=>setTimeLimit(Number(event.target.value))}/></label><label>Memory limit (MiB)<input type="number" min="64" max="1024" value={memoryLimit} onChange={event=>setMemoryLimit(Number(event.target.value))}/></label></div><label className="assessment-check"><input type="checkbox" checked={partial} onChange={event=>setPartial(event.target.checked)}/> Award partial marks for passed tests</label><label>Starter language<select value={starterLanguage} onChange={event=>setStarterLanguage(event.target.value)}><option value="python3">Python 3</option><option value="java21">Java 21</option><option value="cpp20-gcc">C++20</option><option value="c17-gcc">C17</option></select></label><label>Optional starter code<textarea rows={5} value={starterCode[starterLanguage]||''} onChange={event=>setStarterCode(code=>({...code,[starterLanguage]:event.target.value}))}/></label></>}
        {questionType==='CODING'&&<label>{bundleId?'Replace test cases ZIP (optional, up to 15)':'Test cases ZIP (up to 15)'}<input key={editing?.id || problemDraftId || 'new-problem'} type="file" accept=".zip,application/zip" onChange={event => setZip(event.target.files?.[0] || null)}/></label>}
        <label>Visibility<select value={visibility} disabled={maker} onChange={event=>setVisibility(event.target.value)}><option value="PUBLIC">Public — visible to everyone</option><option value="PRIVATE">Private — workspace only</option></select></label>
        {problemDraftId && <p className="admin-help">Draft retained for retry: {problemDraftId}{bundleId ? ` · bundle ${bundleId}` : ''}</p>}
        <button className="primary admin-submit" disabled={busy} onClick={() => void runAction(createAndPublishProblem)}>{busy ? 'Saving…' : editing?'Save revision':questionType==='MCQ'?'Publish MCQ':'Publish coding problem'}</button>{editing&&<button className="secondary" disabled={busy} onClick={clearQuestion}>Cancel edit</button>}
      </section>}

      {canManageContests && section==='contest' && !resultsContest && <section className="panel admin-card">
        <h2>Publish a contest</h2>
        <label>Contest slug<input value={contestSlug} onChange={event => setContestSlug(event.target.value)} placeholder="spring-challenge"/></label>
        <label>Format<select value={format} disabled={!!contestDraftId} onChange={event => {setFormat(event.target.value);setSelectedProblems([]);setContestProblemFilter('ALL');}}><option value="ICPC">Coding + AI debugging · ICPC scoring</option><option value="POINTS">Coding + AI debugging · points</option><option value="MCQ">MCQ only</option><option value="MIXED">Coding + MCQ + AI debugging</option></select></label>
        <label>Start<input type="datetime-local" value={startsAt} onChange={event => setStartsAt(event.target.value)}/></label>
        <label>End<input type="datetime-local" value={endsAt} onChange={event => setEndsAt(event.target.value)}/></label>
        <button className="primary" disabled={busy} onClick={() => void runAction(createContestDraft)}>Create contest draft</button>
        {contestDraftId && <>
          <p className="admin-help">Draft: {contestDraftId}. Select published coding, multiple-choice, and debugging questions; optionally mark questions as skippable without score loss.</p>
          <section className="contest-question-picker" aria-label="Contest question selection">
            <div className="contest-question-tools"><label>Search questions<input value={contestProblemSearch} onChange={event=>setContestProblemSearch(event.target.value)} placeholder="Search by title, category, or difficulty"/></label><label>Question type<select value={contestProblemFilter} onChange={event=>setContestProblemFilter(event.target.value as ContestProblemFilter)}><option value="ALL">All compatible questions</option><option value="CODING">Coding</option><option value="MCQ">Multiple choice</option><option value="AI_ASSISTED">AI-assisted debugging</option><option value="REPOSITORY">Code debugging · AI off</option></select></label></div>
            <div className="contest-question-picker-head"><strong>Available questions</strong><span>{availableProblems.length} match{availableProblems.length===1?'':'es'}</span></div>
            <div className="contest-question-options">{availableProblems.map(problem=>{const selected=selectedProblems.includes(problem.id),bound=boundProblems.includes(problem.id);return <label className={`contest-question-option${selected?' selected':''}${bound?' added':''}`} key={problem.id}><input type="checkbox" checked={selected||bound} disabled={busy||bound} onChange={event=>setSelectedProblems(current=>event.target.checked?[...current,problem.id]:current.filter(id=>id!==problem.id))}/><span className="contest-question-option-copy"><strong>{title(problem.slug)}</strong><small>{problem.question_type==='MCQ'?`MCQ · ${problem.category||'General'}`:problem.question_type==='REPOSITORY'?(problem.ai_enabled?'AI-assisted debugging':'Code debugging · AI off'):`Coding · ${problem.difficulty||'MEDIUM'}`}</small></span><span className="contest-question-option-status">{bound?`Added · #${boundProblems.indexOf(problem.id)+1}`:selected?`Selected · #${selectedProblems.indexOf(problem.id)+1}`:'Select'}</span></label>})}{availableProblems.length===0&&<p className="empty">No published questions match. Try another search or question type.</p>}</div>
            {selectedProblems.length>0&&<div className="contest-question-selection"><div className="contest-question-picker-head"><strong>Selection order</strong><span>{selectedProblems.length} selected · {boundProblems.length} added</span></div>{selectedProblems.map((id,index)=>{const problem=problems.find(item=>item.id===id);if(!problem)return null;return <div className="contest-question-selected" key={id}><span className="position">{index+1}</span><div className="contest-question-selected-main"><strong>{title(problem.slug)}</strong><label className="contest-question-optional"><input type="checkbox" checked={optionalProblems[id]===true} onChange={event=>setOptionalProblems(current=>({...current,[id]:event.target.checked}))}/> Optional · candidates may skip without a score deduction</label></div><div><button type="button" className="secondary" aria-label={`Move ${problem.slug} up`} disabled={busy||index===0} onClick={()=>moveSelectedProblem(id,-1)}>↑</button><button type="button" className="secondary" aria-label={`Move ${problem.slug} down`} disabled={busy||index===selectedProblems.length-1} onClick={()=>moveSelectedProblem(id,1)}>↓</button><button type="button" className="secondary" aria-label={`Remove ${problem.slug}`} disabled={busy} onClick={()=>setSelectedProblems(current=>current.filter(value=>value!==id))}>Remove</button></div></div>})}</div>}
            {boundProblems.length>0&&<p className="contest-question-added-count">{boundProblems.length} question{boundProblems.length===1?'':'s'} already added to the draft.</p>}
          </section>
          <div className="admin-actions"><button className="secondary" disabled={busy || !selectedProblems.length} onClick={() => void runAction(addContestProblems)}>Add selected questions</button><button className="primary" disabled={busy || !boundProblems.length} onClick={() => void runAction(scheduleContest)}>Schedule contest</button></div>
        </>}
      </section>}
    </div>

    {canAuthor&&!maker&&section==='users'&&<section className="panel online-users-card" aria-label="Online users"><span>Online users</span><strong aria-live="polite">{activeSeats===null?'—':activeSeats}</strong></section>}
    {canAuthor&&!maker&&section==='users'&&<section className="panel admin-list user-management-list">
      <div className="panel-head"><span>Registered users</span><span>{managedUsers.length?`${userOffset+1}–${userOffset+managedUsers.length}`:'0 users'}</span></div>
      <div className="admin-actions user-management-tools"><label>Search users by handle or email<input type="search" maxLength={200} value={userSearch} onChange={event=>{userSearchRequest.current++;setUserOffset(0);setUserSearch(event.target.value);}} placeholder="Enter a handle or email"/></label><button className="secondary" disabled={busy} onClick={()=>void downloadManagedUsersCsv()}>Download CSV</button></div>
      {managedUsers.length ? managedUsers.map(account=><div className="admin-row" key={account.id}>
        <span className="admin-row-main"><strong>{account.handle}</strong><small>{account.email}</small></span>
        <span>{account.super_admin?'Super Admin':account.contest_maker?'Personal Contest Maker':'Contestant'}</span>
        <span>{account.status==='ACTIVE'?'Active':'Suspended'}</span>
        {!account.super_admin&&<button className="secondary" disabled={busy} onClick={()=>void runAction(()=>changeUser(account,'status',account.status!=='ACTIVE'))}>{account.status==='ACTIVE'?'Suspend':'Enable'}</button>}
      </div>) : <p className="empty">{userSearch?'No users match that search.':'No registered users on this page.'}</p>}
      <div className="admin-actions"><button className="secondary" disabled={busy||userOffset===0} onClick={()=>void runAction(()=>loadManagedUsers(userOffset-25))}>Previous</button><button className="secondary" disabled={busy||managedUsers.length<25} onClick={()=>void runAction(()=>loadManagedUsers(userOffset+25))}>Next</button></div>
    </section>}
    {canAuthor&&section==='question'&&<section className="panel admin-list">
      <div className="panel-head"><span>Questions</span><span>{problems.length} total</span></div>
      {problems.length ? problems.map(problem => <div className="admin-row" key={problem.id}><span className="admin-row-main"><strong>{title(problem.slug)}</strong><small>{problem.slug}</small></span><span>{problem.question_type==='MCQ'?problem.category:problem.question_type==='REPOSITORY'?'Code debugging':`DSA · ${problem.difficulty}`}</span><span className={problem.visibility==='PUBLIC'?'visibility-public':'visibility-private'}>{problem.visibility==='PUBLIC'?'Public':'Private'}</span><span className="admin-status">{problem.status.toLowerCase()}</span>{canManageWorkspace&&<div className="admin-actions"><button className="secondary" disabled={busy} onClick={()=>void runAction(()=>editQuestion(problem))}>Edit</button><button className="delete-contest" disabled={busy} onClick={()=>void removeQuestion(problem)}>Remove</button></div>}</div>) : <p className="empty">No questions yet.</p>}
      {maker&&<div className="admin-actions"><button className="secondary" disabled={problemOffset===0||busy} onClick={()=>setProblemOffset(value=>value-25)}>Previous</button><button className="secondary" disabled={problems.length<25||busy} onClick={()=>setProblemOffset(value=>value+25)}>Next</button></div>}
    </section>}
    {canManageContests && section==='contest' && !resultsContest && <section className="panel admin-list">
      <div className="panel-head"><span>All contests</span><span>{contests.length} total</span></div>
      {contests.length ? contests.map(contest => <div className="admin-row" key={contest.id}><span className="admin-row-main"><strong>{title(contest.slug)}</strong><small>{contest.slug}</small></span><span className="admin-status">{contest.status.toLowerCase()}</span><span>{contest.format}</span><span>{contest.problem_count} {contest.problem_count===1?'problem':'problems'}</span>{['RUNNING','ENDED'].includes(contest.status)&&<button className="secondary" onClick={()=>window.open(`/admin?evaluate=${contest.id}`,'_blank','noopener,noreferrer')}>Evaluate in new tab ↗</button>}<button className="delete-contest" disabled={busy||['SCHEDULED','RUNNING'].includes(contest.status)} title={['SCHEDULED','RUNNING'].includes(contest.status)?'Active contests cannot be deleted':'Permanently remove contest'} aria-label={`Delete ${contest.slug}`} onClick={()=>void deleteContest(contest)}>Remove</button></div>) : <p className="empty">No contests yet.</p>}
    </section>}
    {canManageContests&&section==='contest'&&resultsContest&&<section className="panel admin-list">
      <div className="panel-head"><span>Results · {title(resultsContest.slug)}</span><div className="admin-actions"><button className="secondary" disabled={resultsLoading} onClick={()=>void loadContestResults(resultsContest)}>Refresh</button><button className="secondary" onClick={closeContestResults}>Close</button></div></div>
      {resultsLoading?<p className="empty">Loading contest results…</p>:resultsNotice?<p className="message" role="alert">{resultsNotice}</p>:contestResults.length?<div className="ranking-table-wrap"><table><thead><tr><th>Rank</th><th>Participant</th><th>Registration</th><th>Attempt</th><th>Solved</th><th>Points</th><th>Penalty</th><th>Camera confidence</th><th>Completed</th><th>Monitoring</th></tr></thead><tbody>{contestResults.map((result,index)=><tr key={result.handle}><td>{index+1}</td><td>{result.handle}</td><td>{result.registration_status.toLowerCase()}</td><td>{result.attempt_status.toLowerCase()}</td><td>{result.solved}</td><td>{result.points}</td><td>{result.penalty}</td><td>{result.camera_confidence_score??'Unavailable'}</td><td>{result.completed_at?new Date(result.completed_at).toLocaleString():'—'}</td><td><button className="secondary" disabled={!result.attempt_id} onClick={()=>void loadMonitoring(result)}>Evidence</button></td></tr>)}</tbody></table></div>:<p className="empty">No participants are registered for this contest yet.</p>}
    </section>}
    {canManageContests&&section==='contest'&&monitoringResult&&<section className="panel admin-card">
      <div className="admin-card-heading"><div><h2>Monitoring · {monitoringResult.handle}</h2><p className="admin-help">Captured evidence and camera confidence are visible only to administrators.</p></div><button className="secondary" onClick={()=>{monitoringRequest.current++;setMonitoringResult(null);setMonitoringDetail(null);setMonitoringNotice('');setEvidence({});}}>Close</button></div>
      <div className="analytics-stats"><div><strong>{monitoringResult.camera_confidence_score??'Unavailable'}</strong><small>Latest camera confidence</small></div><div><strong>{monitoringResult.attempt_status.toLowerCase()}</strong><small>Attempt status</small></div></div>
      {monitoringLoading?<p className="empty">Loading monitoring evidence…</p>:monitoringNotice?<div className="message" role="alert">{monitoringNotice}</div>:monitoringDetail&&<>
        <h3>Captured images</h3><div className="photo-gallery">{monitoringDetail.photos.map(photo=><div key={photo.id}><strong>{photo.kind.toLowerCase().replaceAll('_',' ')}</strong><small>{new Date(photo.created_at).toLocaleString()}</small>{evidence[photo.id]?<img src={evidence[photo.id]} alt={`${photo.kind.toLowerCase().replaceAll('_',' ')} captured during assessment`}/>:<button className="secondary" onClick={()=>void viewEvidence(photo.id)}>View captured image</button>}</div>)}</div>{monitoringDetail.photos.length===0&&<p className="admin-help">No retained images were captured for this attempt.</p>}
        <h3>Camera confidence history</h3>{monitoringDetail.metrics.length?<div className="ranking-table-wrap"><table><thead><tr><th>Recorded</th><th>Confidence</th><th>Monitored</th><th>Unavailable</th></tr></thead><tbody>{monitoringDetail.metrics.map(metric=><tr key={metric.id}><td>{new Date(metric.reported_at).toLocaleString()}</td><td>{metric.score??'Unavailable'}</td><td>{Math.floor(metric.monitored_ms/60000)}m {Math.floor(metric.monitored_ms/1000)%60}s</td><td>{Math.floor(metric.unmonitored_ms/60000)}m {Math.floor(metric.unmonitored_ms/1000)%60}s</td></tr>)}</tbody></table></div>:<p className="admin-help">No camera confidence readings were recorded.</p>}
        <h3>Monitoring events</h3>{monitoringDetail.events.length?monitoringDetail.events.map(event=><div className="assessment-question" key={event.id}><span>{event.event_type.toLowerCase().replaceAll('_',' ')} · {new Date(event.started_at).toLocaleString()}</span><span>{event.reason||'—'}</span></div>):<p className="admin-help">No monitoring events were recorded.</p>}
      </>}
    </section>}
  </div>;
}
