import { useEffect, useState } from 'react';

type AdminApi = (path: string, options?: RequestInit) => Promise<any>;
type Problem = { id: string; slug: string; statement_md: string; question_type: 'CODING'|'MCQ'; category: string; difficulty: string; visibility: string; status: string };
type Contest = { id: string; slug: string; status: string; starts_at: string; ends_at: string; format: string; problem_count: number };
const MCQ_CATEGORIES = ['APTITUDE','OOPS','CN','HLD','LLD','OS','DBMS','SQL','NETWORKING','DATA-STRUCTURES','ALGORITHMS','WEB-DEVELOPMENT','CLOUD-COMPUTING','CYBERSECURITY','QUANTITATIVE-APTITUDE','LOGICAL-REASONING','VERBAL-ABILITY','OTHER'];
const title = (slug: string) => slug.split('-').map(word => word[0]?.toUpperCase() + word.slice(1)).join(' ');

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

export default function AdminPortal({ api, roles, onChanged }: { api: AdminApi; roles: string[]; onChanged: () => void }) {
  const canAuthor = roles.some(role => ['AUTHOR', 'PLATFORM_ADMIN'].includes(role));
  const canManageContests = roles.some(role => ['CONTEST_ADMIN', 'PLATFORM_ADMIN'].includes(role));
  const [problems, setProblems] = useState<Problem[]>([]);
  const [contests, setContests] = useState<Contest[]>([]);
  const [section, setSection] = useState<'question'|'contest'>(canAuthor?'question':'contest');
  const [questionType, setQuestionType] = useState<'CODING'|'MCQ'>('CODING');
  const [category, setCategory] = useState('DSA');
  const [difficulty, setDifficulty] = useState('MEDIUM');
  const [visibility, setVisibility] = useState('PUBLIC');
  const [mcqOptions, setMcqOptions] = useState(['','','','']);
  const [correctOptions, setCorrectOptions] = useState<number[]>([]);
  const [multipleCorrect, setMultipleCorrect] = useState(false);
  const [slug, setSlug] = useState('');
  const [statement, setStatement] = useState(STARTER_STATEMENT);
  const [mcqQuestion, setMcqQuestion] = useState(STARTER_MCQ_QUESTION);
  const [zip, setZip] = useState<File | null>(null);
  const [problemDraftId, setProblemDraftId] = useState('');
  const [bundleId, setBundleId] = useState('');
  const [revisionAttached, setRevisionAttached] = useState(false);
  const [contestSlug, setContestSlug] = useState('');
  const [startsAt, setStartsAt] = useState('');
  const [endsAt, setEndsAt] = useState('');
  const [format, setFormat] = useState('ICPC');
  const [contestDraftId, setContestDraftId] = useState('');
  const [selectedProblems, setSelectedProblems] = useState<string[]>([]);
  const [boundProblems, setBoundProblems] = useState<string[]>([]);
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);

  async function refresh() {
    if(canAuthor||canManageContests)setProblems(await api('/problems/admin') as Problem[]);
    if (canManageContests) setContests(await api('/contests/admin') as Contest[]);
  }

  useEffect(() => {
    if(!canAuthor&&!canManageContests){setNotice('Refreshing administrator access…');void api('/auth/refresh',{method:'POST'}).catch((error:unknown)=>setNotice(String(error)));return;}
    void refresh().catch((error: unknown) => setNotice(String(error)));
  }, [canAuthor,canManageContests]);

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
    if (questionType==='CODING' && !zip) throw new Error('Choose a ZIP containing input/ and output/.');
    if (questionType==='MCQ' && (mcqOptions.length<2 || mcqOptions.some(option=>!option.trim()) || !correctOptions.length
      || (!multipleCorrect && correctOptions.length!==1))) throw new Error('Complete all MCQ options and mark the correct answer.');
    let currentDraft = problemDraftId;
    if (!currentDraft) {
      const draft = await api('/problems', {
        method: 'POST',
        body: JSON.stringify({
          slug: slug.trim(), statementMd: questionStatement, questionType, category: questionType==='CODING'?'DSA':category,
          difficulty, visibility, mcqOptions: questionType==='MCQ'?mcqOptions:[],
          correctOptions: questionType==='MCQ'?correctOptions:[], multipleCorrect
        })
      });
      currentDraft = draft.id;
      setProblemDraftId(currentDraft);
    }
    if (questionType==='CODING') {
      let currentBundle = bundleId;
      if (!currentBundle) {
        const form = new FormData();
        form.append('file', zip!);
        const bundle = await api('/admin/test-bundles/zip', { method: 'POST', body: form });
        currentBundle = bundle.id;
        setBundleId(currentBundle);
      }
      if (!revisionAttached) {
        await api(`/problems/${currentDraft}/revisions`, {
          method: 'POST',
          body: JSON.stringify({ statementMd: questionStatement, bundleId: currentBundle })
        });
        setRevisionAttached(true);
      }
    }
    await api(`/problems/${currentDraft}/publish`, { method: 'POST' });
    setNotice(`Published ${slug.trim()} as ${visibility.toLowerCase()}.`);
    setProblemDraftId('');
    setBundleId('');
    setRevisionAttached(false);
    setSlug('');
    setStatement(STARTER_STATEMENT);
    setMcqQuestion(STARTER_MCQ_QUESTION);
    setZip(null);
    setCorrectOptions([]);
    setMcqOptions(['','','','']);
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
        body: JSON.stringify({ problemId: id, position: ++position, points: 100 })
      });
      setBoundProblems(ids => [...ids, id]);
    }
    setNotice('Selected problems added to the contest draft.');
    await refresh();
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

  const availableProblems=problems.filter(problem=>problem.status==='PUBLISHED'&&problem.visibility==='PUBLIC'
    && (format==='MIXED'||(format==='MCQ'?problem.question_type==='MCQ':problem.question_type==='CODING')));
  return <div className="admin-portal">
    {notice && <div className="message" role="status">{notice}</div>}
    {!canAuthor&&!canManageContests&&<section className="panel admin-card"><h2>Administrator access required</h2><p className="admin-help">The saved session does not have author or contest administrator permissions. If this account was just promoted, refresh the page; otherwise sign in with an administrator account.</p><button className="secondary" onClick={()=>location.assign('/login')}>Sign in again</button></section>}
    <div className="admin-sections" role="tablist" aria-label="Admin sections">
      {canAuthor&&<button className={section==='question'?'active':''} onClick={()=>setSection('question')}>Publish a question</button>}
      {canManageContests&&<button className={section==='contest'?'active':''} onClick={()=>setSection('contest')}>Publish a contest</button>}
    </div>
    <div className="admin-grid">
      {canAuthor && section==='question' && <section className="panel admin-card">
        <div className="admin-card-heading"><div><span className="admin-kicker">QUESTION BUILDER</span><h2>Publish a question</h2></div><span className="admin-step">01 / 01</span></div>
        <p className="admin-help">Choose a question format first. The form adapts to include only the fields that format needs.</p>
        <label>Question type<select value={questionType} onChange={event=>setQuestionType(event.target.value as 'CODING'|'MCQ')}><option value="CODING">Coding · DSA</option><option value="MCQ">Multiple choice</option></select></label>
        {questionType==='CODING' ? <>
          <div className="admin-field-row">
            <label>Category<input value="Data structures & algorithms" readOnly/></label>
            <label>Difficulty<select value={difficulty} onChange={event=>setDifficulty(event.target.value)}><option value="EASY">Easy</option><option value="MEDIUM">Medium</option><option value="HARD">Hard</option></select></label>
          </div>
        </> : <>
          <label>MCQ category<select value={category} onChange={event=>setCategory(event.target.value)}>{MCQ_CATEGORIES.map(value=><option key={value} value={value}>{value.replaceAll('-',' ')}</option>)}</select></label>
          <label>Question prompt<textarea className="mcq-question-editor" value={mcqQuestion} onChange={event=>setMcqQuestion(event.target.value)} placeholder="Write the question for candidates. You can include multiple lines, code, or formulas." rows={5}/></label>
          <div className="admin-mcq-settings">
            <label>Answer type<select value={multipleCorrect?'MULTIPLE':'SINGLE'} onChange={event=>{const multiple=event.target.value==='MULTIPLE';setMultipleCorrect(multiple);if(!multiple)setCorrectOptions(current=>current.slice(0,1));}}><option value="SINGLE">One correct answer</option><option value="MULTIPLE">Multiple correct answers</option></select></label>
            <label>Number of options<select value={mcqOptions.length} onChange={event=>{const count=Number(event.target.value);setMcqOptions(current=>Array.from({length:count},(_,index)=>current[index]||''));setCorrectOptions(current=>current.filter(index=>index<count));}}>{Array.from({length:9},(_,index)=>index+2).map(count=><option key={count} value={count}>{count} options</option>)}</select></label>
          </div>
          <div className="mcq-admin-options"><div><strong>Answer choices</strong><p className="admin-help">Mark {multipleCorrect?'every':'the'} correct option{multipleCorrect?'s':''} below.</p></div>{mcqOptions.map((option,index)=><div className="mcq-admin-option" key={index}><span className="mcq-admin-letter">{String.fromCharCode(65+index)}</span><input aria-label={`Option ${index+1}`} value={option} onChange={event=>setMcqOptions(current=>current.map((value,item)=>item===index?event.target.value:value))} placeholder={`Enter option ${String.fromCharCode(65+index)}`}/><label className="correct-option"><input type={multipleCorrect?'checkbox':'radio'} name="mcq-correct" checked={correctOptions.includes(index)} onChange={()=>setCorrectOptions(current=>multipleCorrect?(current.includes(index)?current.filter(value=>value!==index):[...current,index]):[index])}/><span>Correct</span></label></div>)}</div>
        </>}
        <label>Problem slug<input value={slug} onChange={event => setSlug(event.target.value)} placeholder="two-sum"/></label>
        {questionType==='CODING'&&<label>Problem statement<textarea className="admin-statement" value={statement} onChange={event => setStatement(event.target.value)}/><span className="admin-help">Use the template headings for the problem, input, output, examples, and constraints.</span></label>}
        {questionType==='CODING'&&<label>Test cases ZIP<input key={problemDraftId || 'new-problem'} type="file" accept=".zip,application/zip" onChange={event => setZip(event.target.files?.[0] || null)}/></label>}
        <label>Visibility<select value={visibility} onChange={event=>setVisibility(event.target.value)}><option value="PUBLIC">Public — visible to everyone</option><option value="PRIVATE">Private — admin only</option></select></label>
        {problemDraftId && <p className="admin-help">Draft retained for retry: {problemDraftId}{bundleId ? ` · bundle ${bundleId}` : ''}</p>}
        <button className="primary admin-submit" disabled={busy} onClick={() => void runAction(createAndPublishProblem)}>{busy ? 'Publishing…' : questionType==='MCQ'?'Publish MCQ':'Publish coding problem'}</button>
      </section>}

      {canManageContests && section==='contest' && <section className="panel admin-card">
        <h2>Publish a contest</h2>
        <label>Contest slug<input value={contestSlug} onChange={event => setContestSlug(event.target.value)} placeholder="spring-challenge"/></label>
        <label>Format<select value={format} onChange={event => {setFormat(event.target.value);setSelectedProblems([]);}}><option value="ICPC">Coding · ICPC</option><option value="POINTS">Coding · Points</option><option value="MCQ">MCQ only</option><option value="MIXED">Coding + MCQ</option></select></label>
        <label>Start<input type="datetime-local" value={startsAt} onChange={event => setStartsAt(event.target.value)}/></label>
        <label>End<input type="datetime-local" value={endsAt} onChange={event => setEndsAt(event.target.value)}/></label>
        <button className="primary" disabled={busy} onClick={() => void runAction(createContestDraft)}>Create contest draft</button>
        {contestDraftId && <>
          <p className="admin-help">Draft: {contestDraftId}. Select its published problems, then add and schedule it.</p>
          <label>{format==='MIXED'?'Published coding and MCQ questions':'Published questions'}<select multiple value={selectedProblems} onChange={event => setSelectedProblems(Array.from(event.target.selectedOptions, option => option.value))}>{availableProblems.map(problem => <option key={problem.id} value={problem.id}>{problem.slug} · {problem.question_type==='MCQ'?`MCQ ${problem.category}`:'Coding'}</option>)}</select></label>
          <div className="admin-actions"><button className="secondary" disabled={busy} onClick={() => void runAction(addContestProblems)}>Add selected problems</button><button className="primary" disabled={busy || !boundProblems.length} onClick={() => void runAction(scheduleContest)}>Schedule contest</button></div>
        </>}
      </section>}
    </div>

    {section==='question'&&<section className="panel admin-list">
      <div className="panel-head"><span>Questions</span><span>{problems.length} total</span></div>
      {problems.length ? problems.map(problem => <div className="admin-row" key={problem.id}><span className="admin-row-main"><strong>{title(problem.slug)}</strong><small>{problem.slug}</small></span><span>{problem.question_type==='MCQ'?problem.category:`DSA · ${problem.difficulty}`}</span><span className={problem.visibility==='PUBLIC'?'visibility-public':'visibility-private'}>{problem.visibility==='PUBLIC'?'Public':'Private'}</span><span className="admin-status">{problem.status.toLowerCase()}</span></div>) : <p className="empty">No questions yet.</p>}
    </section>}
    {canManageContests && section==='contest' && <section className="panel admin-list">
      <div className="panel-head"><span>All contests</span><span>{contests.length} total</span></div>
      {contests.length ? contests.map(contest => <div className="admin-row" key={contest.id}><span className="admin-row-main"><strong>{title(contest.slug)}</strong><small>{contest.slug}</small></span><span className="admin-status">{contest.status.toLowerCase()}</span><span>{contest.format}</span><span>{contest.problem_count} {contest.problem_count===1?'problem':'problems'}</span><button className="delete-contest" disabled={busy||['SCHEDULED','RUNNING'].includes(contest.status)} title={['SCHEDULED','RUNNING'].includes(contest.status)?'Active contests cannot be deleted':'Permanently remove contest'} aria-label={`Delete ${contest.slug}`} onClick={()=>void deleteContest(contest)}>Remove</button></div>) : <p className="empty">No contests yet.</p>}
    </section>}
  </div>;
}
