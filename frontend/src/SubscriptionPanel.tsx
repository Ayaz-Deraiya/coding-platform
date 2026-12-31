import { type FormEvent, useEffect, useMemo, useRef, useState } from 'react';

type Api = (path:string,options?:RequestInit)=>Promise<any>;
type Plan = {plan_key:string;display_name:string;monthly_price_inr:number|string|null;contestant_limit:number|null;candidate_attempt_limit:number|null;ai_request_limit:number|null;storage_limit_bytes:number|null;validity_days:number|null;contest_limit:number|null;enabled?:boolean};
type Subscription = {id?:string;plan_key?:string;display_name?:string;status:string;starts_at?:string;expires_at?:string|null;price_inr?:number|string|null;contestant_limit?:number|null;candidate_attempt_limit?:number|null;ai_request_limit?:number|null;storage_limit_bytes?:number|null;additional_candidate_attempts?:number;additional_ai_requests?:number;contests_used?:number;contest_limit?:number|null;candidate_attempts_used?:number;ai_requests_used?:number};
type AdminAccount = {workspace_id:string|null;owner_id:string;handle:string;email:string;subscription_id?:string;plan_key?:string;plan_name?:string;status?:string;starts_at?:string;expires_at?:string|null;price_inr?:number|string|null;contestant_limit?:number|null;candidate_attempt_limit?:number|null;ai_request_limit?:number|null;storage_limit_bytes?:number|null;additional_candidate_attempts?:number;additional_ai_requests?:number;contests_used?:number;contest_limit?:number|null;candidate_attempts_used?:number;ai_requests_used?:number};
const SALES_EMAIL='onlinejudgebusiness@gmail.com';
const SALES_PHONE='+91 9099046674';
const money=(value:number|string|null|undefined)=>value==null?'Custom':`₹${Number(value).toLocaleString('en-IN')}`;
const expiryDate=(value?:string|null)=>value?new Date(value).toLocaleString():'No expiry set';
const localDate=(value?:string|null)=>value?new Date(value).toISOString().slice(0,16):'';
const numberOrNull=(value:string)=>value.trim()===''?null:Number(value);

function SalesContact({label='Contact Sales'}:{label?:string}) {
  return <div className="subscription-contact"><strong>{label}</strong><div><a href={`mailto:${SALES_EMAIL}`}>{SALES_EMAIL}</a><a href={`tel:${SALES_PHONE.replaceAll(' ','')}`}>{SALES_PHONE}</a></div></div>;
}

function ContactButtons({status}:{status?:string}) {
  return <div className="subscription-contact-actions">
    <a className="primary" href={`mailto:${SALES_EMAIL}?subject=${encodeURIComponent(status==='EXPIRED'?'Subscription renewal request':'Subscription upgrade request')}`}>{status==='EXPIRED'?'Renew Subscription':'Request Upgrade'}</a>
    <a className="secondary" href={`mailto:${SALES_EMAIL}`}>Contact Sales</a>
  </div>;
}

function statusLabel(value?:string) {
  return value?value.toLowerCase().replaceAll('_',' ').replace(/\b\w/g,letter=>letter.toUpperCase()):'Not assigned';
}

export function SubscriptionSummary({api,onEntitlementChange}:{api:Api;onEntitlementChange?:(active:boolean)=>void}) {
  const [subscription,setSubscription]=useState<Subscription|null>(null);
  const [error,setError]=useState('');
  const [today,setToday]=useState(Date.now());
  const apiRef=useRef(api);
  apiRef.current=api;
  useEffect(()=>{let live=true;void apiRef.current('/subscriptions/me').then(result=>{if(live)setSubscription(result);}).catch(reason=>{if(live)setError(reason instanceof Error?reason.message:String(reason));});return()=>{live=false;};},[]);
  useEffect(()=>{const timer=window.setInterval(()=>setToday(Date.now()),60000);return()=>window.clearInterval(timer);},[]);
  const days=subscription?.expires_at?Math.ceil((new Date(subscription.expires_at).getTime()-today)/86400000):null;
  const expired=!!subscription&&(subscription.status==='EXPIRED'||(subscription.expires_at!==null&&subscription.expires_at!==undefined&&new Date(subscription.expires_at).getTime()<today));
  const canManageWorkspace=!!subscription&&['ACTIVE','TRIAL'].includes(subscription.status)&&(!subscription.expires_at||new Date(subscription.expires_at).getTime()>=today);
  useEffect(()=>{if(error)onEntitlementChange?.(false);else if(subscription)onEntitlementChange?.(canManageWorkspace);},[error,subscription,canManageWorkspace,onEntitlementChange]);
  if(error)return <section className="subscription-summary"><span className="admin-help">Subscription status could not be loaded: {error}</span></section>;
  if(!subscription)return <section className="subscription-summary"><span className="admin-help">Loading subscription status…</span></section>;
  return <section className={`subscription-summary${expired?' expired':''}`} aria-live="polite">
    <div><strong>{expired?'Subscription expired':`${subscription.display_name||'Subscription'} · ${statusLabel(subscription.status)}`}</strong><span>{expired?'Paid features are disabled.':days===null?'No expiration date is configured.':days===0?'Expires today':`${Math.max(0,days)} days remaining`} · {expiryDate(subscription.expires_at)}</span></div>
    {expired&&<p>Your subscription has expired. Paid features have been disabled. To renew your subscription and restore access, please contact our business team.</p>}
    <SalesContact label={expired?'Renewal support':'Subscription support'}/>
  </section>;
}

export default function SubscriptionPanel({api,admin=false}:{api:Api;admin?:boolean}) {
  const [plans,setPlans]=useState<Plan[]>([]);
  const [accountRows,setAccountRows]=useState<AdminAccount[]>([]);
  const [selectedAccountId,setSelectedAccountId]=useState('');
  const [accountSearch,setAccountSearch]=useState('');
  const [workspaceDetail,setWorkspaceDetail]=useState<any>(null);
  const [subscription,setSubscription]=useState<Subscription|null>(null);
  const [loading,setLoading]=useState(true);
  const [notice,setNotice]=useState('');
  const [reason,setReason]=useState('');
  const [planKey,setPlanKey]=useState('TRIAL');
  const [status,setStatus]=useState('TRIAL');
  const [startsAt,setStartsAt]=useState(()=>localDate(new Date().toISOString()));
  const [expiresAt,setExpiresAt]=useState('');
  const [price,setPrice]=useState('');
  const [contestants,setContestants]=useState('');
  const [attempts,setAttempts]=useState('');
  const [aiLimit,setAiLimit]=useState('');
  const [storageLimit,setStorageLimit]=useState('');
  const [additionalAttempts,setAdditionalAttempts]=useState('');
  const [additionalAi,setAdditionalAi]=useState('');
  const [paymentAmount,setPaymentAmount]=useState('');
  const [paymentReference,setPaymentReference]=useState('');
  const [paymentNotes,setPaymentNotes]=useState('');
  const [paymentDate,setPaymentDate]=useState(()=>localDate(new Date().toISOString()));
  const [editPlan,setEditPlan]=useState('');
  const [planPrice,setPlanPrice]=useState('');
  const [planContestants,setPlanContestants]=useState('');
  const [planAttempts,setPlanAttempts]=useState('');
  const [planAi,setPlanAi]=useState('');
  const [planStorage,setPlanStorage]=useState('');
  const [planValidity,setPlanValidity]=useState('');
  const [planContests,setPlanContests]=useState('');
  const [planEnabled,setPlanEnabled]=useState(true);
  const [planReason,setPlanReason]=useState('');
  const [today,setToday]=useState(Date.now());
  const selected=accountRows.find(row=>row.owner_id===selectedAccountId);
  const filteredAccounts=accountRows.filter(row=>`${row.handle} ${row.email}`.toLowerCase().includes(accountSearch.trim().toLowerCase()));
  const currentDays=useMemo(()=>subscription?.expires_at?Math.ceil((new Date(subscription.expires_at).getTime()-today)/86400000):null,[subscription,today]);
  useEffect(()=>{const timer=window.setInterval(()=>setToday(Date.now()),60000);return()=>window.clearInterval(timer);},[]);

  async function loadPublicPlans() {
    const found=await api('/subscriptions/plans') as Plan[];
    setPlans(found);
  }
  async function loadAdminData() {
    setLoading(true);
    try {
      const [accounts,allPlans]=await Promise.all([api('/admin/subscriptions/accounts'),api('/admin/subscriptions/plans')]) as [AdminAccount[],Plan[]];
      setAccountRows(accounts);
      setPlans(allPlans);
      setSelectedAccountId(current=>accounts.some(account=>account.owner_id===current)?current:accounts[0]?.owner_id||'');
      setEditPlan(current=>current||allPlans[0]?.plan_key||'');
    } catch(error) { setNotice(error instanceof Error?error.message:String(error)); }
    finally { setLoading(false); }
  }
  useEffect(()=>{if(admin)void loadAdminData();else void loadPublicPlans().catch(error=>setNotice(error instanceof Error?error.message:String(error)));},[admin]);
  useEffect(()=>{
    if(!admin||!selectedAccountId)return;
    let live=true;
    setLoading(true);
    void api(`/admin/subscriptions/accounts/${selectedAccountId}`).then(detail=>{
      if(!live)return;
      setWorkspaceDetail(detail);
      const current=detail.subscription as Subscription;
      setSubscription(current);
      const chosen=plans.find(plan=>plan.plan_key===(current.plan_key||'TRIAL'));
      setPlanKey(current.plan_key||'TRIAL');
      setStatus(current.status==='UNASSIGNED'?'TRIAL':current.status);
      setStartsAt(localDate(current.starts_at)||localDate(new Date().toISOString()));
      setExpiresAt(localDate(current.expires_at));
      setPrice(current.price_inr==null?'':String(current.price_inr));
      setContestants(current.contestant_limit==null?'':String(current.contestant_limit));
      setAttempts(current.candidate_attempt_limit==null?'':String(current.candidate_attempt_limit));
      setAiLimit(current.ai_request_limit==null?'':String(current.ai_request_limit));
      setStorageLimit(current.storage_limit_bytes==null?'':String(current.storage_limit_bytes));
      setAdditionalAttempts(current.additional_candidate_attempts?String(current.additional_candidate_attempts):'');
      setAdditionalAi(current.additional_ai_requests?String(current.additional_ai_requests):'');
      if(chosen)setEditPlan(chosen.plan_key);
    }).catch(error=>{if(live)setNotice(error instanceof Error?error.message:String(error));}).finally(()=>{if(live)setLoading(false);});
    return()=>{live=false;};
  },[admin,selectedAccountId]);
  useEffect(()=>{
    const plan=plans.find(item=>item.plan_key===editPlan);
    if(!plan)return;
    setPlanPrice(plan.monthly_price_inr==null?'':String(plan.monthly_price_inr));
    setPlanContestants(plan.contestant_limit==null?'':String(plan.contestant_limit));
    setPlanAttempts(plan.candidate_attempt_limit==null?'':String(plan.candidate_attempt_limit));
    setPlanAi(plan.ai_request_limit==null?'':String(plan.ai_request_limit));
    setPlanStorage(plan.storage_limit_bytes==null?'':String(plan.storage_limit_bytes));
    setPlanValidity(plan.validity_days==null?'':String(plan.validity_days));
    setPlanContests(plan.contest_limit==null?'':String(plan.contest_limit));
    setPlanEnabled(plan.enabled!==false);
  },[editPlan,plans]);

  async function saveSubscription(event:FormEvent) {
    event.preventDefault();
    if(!selectedAccountId||reason.trim().length<3)throw new Error('Select an account and provide a reason for the subscription change.');
    if(!startsAt)throw new Error('Enter a subscription start date.');
    await api(`/admin/subscriptions/accounts/${selectedAccountId}/subscription`,{method:'PUT',body:JSON.stringify({
      planKey,status,startsAt:new Date(startsAt).toISOString(),expiresAt:expiresAt?new Date(expiresAt).toISOString():null,
      customPriceInr:numberOrNull(price),contestantLimit:numberOrNull(contestants),candidateAttemptLimit:numberOrNull(attempts),
      aiRequestLimit:numberOrNull(aiLimit),storageLimitBytes:numberOrNull(storageLimit),
      additionalCandidateAttempts:numberOrNull(additionalAttempts),additionalAiRequests:numberOrNull(additionalAi),reason:reason.trim()
    })});
    setReason('');setNotice('Subscription updated and audit history recorded.');
    await loadAdminData();
    const detail=await api(`/admin/subscriptions/accounts/${selectedAccountId}`);
    setWorkspaceDetail(detail);setSubscription(detail.subscription);
  }
  async function grantSubscription(event:FormEvent) {
    event.preventDefault();
    const plan=plans.find(item=>item.plan_key===planKey);
    if(!selectedAccountId||!plan)throw new Error('Select an account and an available plan.');
    if(plan.enabled===false)throw new Error('This plan is unavailable. Choose another plan.');
    setLoading(true);
    try {
      await api(`/admin/subscriptions/accounts/${selectedAccountId}/subscription`,{method:'PUT',body:JSON.stringify({
        planKey,status:planKey==='TRIAL'?'TRIAL':'ACTIVE',reason:'Subscription plan granted by Super Admin'
      })});
      await loadAdminData();
      const detail=await api(`/admin/subscriptions/accounts/${selectedAccountId}`);
      setWorkspaceDetail(detail);setSubscription(detail.subscription);
      const current=detail.subscription as Subscription;
      setStatus(current.status);
      setStartsAt(localDate(current.starts_at)||localDate(new Date().toISOString()));
      setExpiresAt(localDate(current.expires_at));
      setPrice(current.price_inr==null?'':String(current.price_inr));
      setContestants(current.contestant_limit==null?'':String(current.contestant_limit));
      setAttempts(current.candidate_attempt_limit==null?'':String(current.candidate_attempt_limit));
      setAiLimit(current.ai_request_limit==null?'':String(current.ai_request_limit));
      setStorageLimit(current.storage_limit_bytes==null?'':String(current.storage_limit_bytes));
      setAdditionalAttempts(current.additional_candidate_attempts?String(current.additional_candidate_attempts):'');
      setAdditionalAi(current.additional_ai_requests?String(current.additional_ai_requests):'');
      setReason('');
      setNotice(`${plan.display_name} granted to ${selected?.handle||'the selected account'}. Workspace access is ready.`);
    } finally { setLoading(false); }
  }
  async function savePlan(event:FormEvent) {
    event.preventDefault();
    if(!editPlan||planReason.trim().length<3)throw new Error('Select a plan and enter a reason for this change.');
    await api(`/admin/subscriptions/plans/${editPlan}`,{method:'PUT',body:JSON.stringify({
      monthlyPriceInr:numberOrNull(planPrice),contestantLimit:numberOrNull(planContestants),
      candidateAttemptLimit:numberOrNull(planAttempts),aiRequestLimit:numberOrNull(planAi),
      storageLimitBytes:numberOrNull(planStorage),validityDays:numberOrNull(planValidity),
      contestLimit:numberOrNull(planContests),enabled:planEnabled,reason:planReason.trim()
    })});
    setPlanReason('');setNotice(`${editPlan} plan updated.`);
    await loadAdminData();
  }
  async function recordPayment(event:FormEvent) {
    event.preventDefault();
    if(!selected?.workspace_id||!paymentReference.trim())throw new Error('Assign a subscription and enter the transaction reference.');
    await api(`/admin/subscriptions/workspaces/${selected.workspace_id}/payments`,{method:'POST',body:JSON.stringify({
      amountInr:numberOrNull(paymentAmount),transactionReference:paymentReference.trim(),
      receivedAt:new Date(paymentDate).toISOString(),notes:paymentNotes
    })});
    setPaymentReference('');setPaymentAmount('');setPaymentNotes('');setNotice('Manual payment recorded.');
    const detail=await api(`/admin/subscriptions/accounts/${selectedAccountId}`);
    setWorkspaceDetail(detail);
  }
  async function adminAction(work:()=>Promise<void>) {
    setNotice('');
    try { await work(); } catch(error) { setNotice(error instanceof Error?error.message:String(error)); }
  }
  async function refreshMaker() {
    setLoading(true);
    try { setSubscription(await api('/subscriptions/me')); }
    catch(error) { setNotice(error instanceof Error?error.message:String(error)); }
    finally { setLoading(false); }
  }
  useEffect(()=>{if(!admin)void refreshMaker();},[admin]);

  if(!admin) {
    const expired=subscription?.status==='EXPIRED'||(currentDays!==null&&currentDays<0);
    return <div className="subscription-page">
      {notice&&<div className="message" role="status">{notice}</div>}
      {loading?<section className="panel empty">Loading subscription information…</section>:<section className={`panel subscription-current${expired?' expired':''}`}>
        <div className="subscription-current-heading"><div><span className="admin-kicker">SUBSCRIPTION MANAGEMENT</span><h2>{subscription?.display_name||'Subscription not assigned'}</h2></div><span className={`subscription-status status-${(subscription?.status||'unassigned').toLowerCase()}`}>{statusLabel(subscription?.status)}</span></div>
        {expired&&<p className="subscription-expired-message">Your subscription has expired. Paid features have been disabled. To renew your subscription and restore access, please contact our business team.</p>}
        <div className="subscription-stats">
          <div><small>Valid through</small><strong>{expiryDate(subscription?.expires_at)}</strong><span>{currentDays===null?'No countdown configured':currentDays<0?'Expired':currentDays===0?'Expires today':`${currentDays} day${currentDays===1?'':'s'} remaining`}</span></div>
          <div><small>Concurrent contestants</small><strong>{subscription?.contestant_limit??'Custom'}</strong><span>Current plan limit</span></div>
          <div><small>Candidate attempts</small><strong>{subscription?.candidate_attempts_used??0}{subscription?.candidate_attempt_limit==null?'':` / ${subscription.candidate_attempt_limit+(subscription.additional_candidate_attempts||0)}`}</strong><span>Usage for this subscription</span></div>
          <div><small>AI requests</small><strong>{subscription?.ai_requests_used??0}{subscription?.ai_request_limit==null?'':` / ${subscription.ai_request_limit+(subscription.additional_ai_requests||0)}`}</strong><span>{subscription?.ai_request_limit==null?'Limit configured by your administrator':'Usage for this subscription'}</span></div>
        </div>
        {subscription?.contest_limit!=null&&<p className="subscription-trial-usage">Trial contests: {subscription.contests_used??0} of {subscription.contest_limit} used.</p>}
        {subscription?.storage_limit_bytes==null?<p className="admin-help">Storage limit: configured by your administrator.</p>:<p className="admin-help">Storage limit: {(subscription.storage_limit_bytes/1024/1024).toLocaleString()} MB.</p>}
      </section>}
      <section className="panel subscription-contact-panel"><h2>Upgrade or renew by contacting our business team</h2><p>To purchase, upgrade or renew a subscription, our team will assist you in selecting and activating the appropriate plan for your organization. No online checkout or automated payment is available.</p><SalesContact/><ContactButtons status={expired?'EXPIRED':subscription?.status}/></section>
      <section className="subscription-plan-grid">{plans.map(plan=><article className="panel subscription-plan-card" key={plan.plan_key}><span className="admin-kicker">{plan.plan_key==='TRIAL'?'GET STARTED':plan.plan_key==='ENTERPRISE'?'TAILORED PLAN':'SUBSCRIPTION PLAN'}</span><h3>{plan.display_name}</h3><strong className="subscription-price">{money(plan.monthly_price_inr)}{plan.monthly_price_inr!=null&&plan.plan_key!=='TRIAL'?<small> / month</small>:null}</strong><ul><li>{plan.contestant_limit??'Custom'} concurrent contestants</li><li>{plan.candidate_attempt_limit??'Custom'} candidate attempts</li><li>{plan.validity_days?`${plan.validity_days} days validity`:plan.plan_key==='TRIAL'?'Manual validity':'Custom validity'}</li>{plan.contest_limit&&<li>Up to {plan.contest_limit} contests</li>}{plan.plan_key==='TRIAL'&&<li>Ends after 30 days or 5 contests, whichever comes first</li>}<li>AI and storage allowances configured by your administrator</li></ul><a className="secondary" href={`mailto:${SALES_EMAIL}?subject=${encodeURIComponent(`${plan.display_name} subscription request`)}`}>{plan.plan_key==='ENTERPRISE'?'Contact for Enterprise Plan':plan.plan_key==='TRIAL'?'Contact Sales':expired?'Renew Subscription':'Request Upgrade'}</a></article>)}</section>
      <p className="subscription-pricing-note">To purchase, upgrade or renew a subscription, please contact our business team. Our team will assist you in selecting and activating the appropriate plan for your organization.</p>
      <SalesContact label="Contact us"/>
    </div>;
  }

  const planHistory=(workspaceDetail?.history?.modifications||[]) as any[];
  const paymentHistory=(workspaceDetail?.history?.payments||[]) as any[];
  const selectedPlan=plans.find(plan=>plan.plan_key===planKey);
  const selectedAdminSubscription=subscription;
  return <div className="subscription-page subscription-admin">
    {notice&&<div className="message" role="status">{notice}</div>}
    <section className="panel admin-card subscription-admin-select"><div><span className="admin-kicker">MANUAL SUBSCRIPTION</span><h2>Choose an account</h2></div>
      {loading&&!accountRows.length?<p className="empty">Loading accounts…</p>:accountRows.length?<><label>Find an account by name or email<input type="search" value={accountSearch} onChange={event=>{const value=event.target.value;const matches=accountRows.filter(row=>`${row.handle} ${row.email}`.toLowerCase().includes(value.trim().toLowerCase()));setAccountSearch(value);setSelectedAccountId(current=>matches.some(row=>row.owner_id===current)?current:matches[0]?.owner_id||'');}} placeholder="Start typing a name or email"/></label>{filteredAccounts.length?<label>Account<select value={selectedAccountId} onChange={event=>setSelectedAccountId(event.target.value)}>{filteredAccounts.map(row=><option value={row.owner_id} key={row.owner_id}>{row.handle} · {row.email} · {row.plan_name||'No plan'}</option>)}</select></label>:<p className="empty">No accounts match that search.</p>}</>:<p className="empty">No accounts are available.</p>}
    </section>
    <form className="panel admin-card subscription-admin-grant" onSubmit={event=>void adminAction(()=>grantSubscription(event))}>
      <div className="subscription-admin-grant-heading"><div><span className="admin-kicker">ASSIGN ACCESS</span><h2>Grant a plan</h2></div>{selected&&<p>Current plan: <strong>{selected.plan_name||'None'}</strong> · {statusLabel(selected.status)}</p>}</div>
      <label>Plan<select value={planKey} disabled={!selectedAccountId||loading} onChange={event=>setPlanKey(event.target.value)}>{plans.map(plan=><option value={plan.plan_key} key={plan.plan_key} disabled={plan.enabled===false}>{plan.display_name}{plan.enabled===false?' · unavailable':''}</option>)}</select></label>
      {selectedPlan&&<p className="admin-help">{money(selectedPlan.monthly_price_inr)} · {selectedPlan.contestant_limit??'Custom'} concurrent contestants · {selectedPlan.candidate_attempt_limit??'Custom'} candidate attempts</p>}
      <button className="primary" disabled={!selectedAccountId||!selectedPlan||selectedPlan.enabled===false||loading}>{loading?'Applying…':'Grant plan'}</button>
    </form>
    <details className="panel subscription-admin-advanced">
      <summary>Advanced settings</summary>
      <div className="subscription-admin-advanced-content">
    {selected&&<section className="panel admin-card subscription-admin-current"><h2>{selected.handle} · current status</h2><div className="subscription-stats"><div><small>Plan</small><strong>{selected.plan_name||'Unassigned'}</strong></div><div><small>Status</small><strong>{statusLabel(selected.status)}</strong></div><div><small>Expiration</small><strong>{expiryDate(selected.expires_at)}</strong></div><div><small>Usage</small><strong>{selected.candidate_attempts_used??0} / {selected.candidate_attempt_limit??'Custom'} attempts</strong></div></div></section>}
    {selected&&<form className="panel admin-card subscription-admin-form" onSubmit={event=>void adminAction(()=>saveSubscription(event))}><h2>Assign or modify subscription</h2>
      <div className="admin-field-row"><label>Plan<select value={planKey} onChange={event=>setPlanKey(event.target.value)}>{plans.map(plan=><option value={plan.plan_key} key={plan.plan_key}>{plan.display_name}</option>)}</select></label><label>Status<select value={status} onChange={event=>setStatus(event.target.value)}><option value="TRIAL">TRIAL</option><option value="ACTIVE">ACTIVE</option><option value="EXPIRED">EXPIRED</option><option value="SUSPENDED">SUSPENDED</option><option value="REVOKED">REVOKED</option></select></label></div>
      <div className="admin-field-row"><label>Start date<input type="datetime-local" required value={startsAt} onChange={event=>setStartsAt(event.target.value)}/></label><label>Expiration date<input type="datetime-local" value={expiresAt} onChange={event=>setExpiresAt(event.target.value)}/></label></div>
      <label>Custom monthly price in INR<input type="number" min="0" step="0.01" value={price} placeholder={selectedPlan?.monthly_price_inr==null?'Custom':String(selectedPlan.monthly_price_inr)} onChange={event=>setPrice(event.target.value)}/></label>
      <div className="admin-field-row"><label>Concurrent contestant limit<input type="number" min="1" value={contestants} placeholder={String(selectedPlan?.contestant_limit??'Custom')} onChange={event=>setContestants(event.target.value)}/></label><label>Candidate attempt limit<input type="number" min="1" value={attempts} placeholder={String(selectedPlan?.candidate_attempt_limit??'Custom')} onChange={event=>setAttempts(event.target.value)}/></label></div>
      <div className="admin-field-row"><label>AI request allowance<input type="number" min="0" value={aiLimit} placeholder={selectedPlan?.ai_request_limit==null?'Set by plan':''} onChange={event=>setAiLimit(event.target.value)}/></label><label>Storage limit (bytes)<input type="number" min="0" value={storageLimit} placeholder={selectedPlan?.storage_limit_bytes==null?'Set by plan':''} onChange={event=>setStorageLimit(event.target.value)}/></label></div>
      <div className="admin-field-row"><label>Additional candidate attempt credits<input type="number" min="0" value={additionalAttempts} onChange={event=>setAdditionalAttempts(event.target.value)}/></label><label>Additional AI request credits<input type="number" min="0" value={additionalAi} onChange={event=>setAdditionalAi(event.target.value)}/></label></div>
      <label>Reason for change<textarea required minLength={3} maxLength={1000} value={reason} onChange={event=>setReason(event.target.value)} placeholder="e.g. Manual renewal approved by business team"/></label>
      <button className="primary" disabled={loading}>Save subscription</button>
    </form>}
    {selected?.workspace_id&&<form className="panel admin-card" onSubmit={event=>void adminAction(()=>recordPayment(event))}><h2>Record manual payment</h2><p className="admin-help">Record a payment received outside this platform. No gateway or checkout is used.</p><div className="admin-field-row"><label>Amount (INR)<input required min="0" step="0.01" type="number" value={paymentAmount} onChange={event=>setPaymentAmount(event.target.value)}/></label><label>Received on<input required type="datetime-local" value={paymentDate} onChange={event=>setPaymentDate(event.target.value)}/></label></div><label>Transaction reference<input required maxLength={240} value={paymentReference} onChange={event=>setPaymentReference(event.target.value)}/></label><label>Notes<textarea maxLength={2000} value={paymentNotes} onChange={event=>setPaymentNotes(event.target.value)}/></label><button className="secondary">Record payment</button></form>}
    <form className="panel admin-card" onSubmit={event=>void adminAction(()=>savePlan(event))}><h2>Configure plan catalog</h2><label>Plan<select value={editPlan} onChange={event=>setEditPlan(event.target.value)}>{plans.map(plan=><option value={plan.plan_key} key={plan.plan_key}>{plan.display_name}</option>)}</select></label><label>Monthly price in INR<input type="number" min="0" step="0.01" value={planPrice} onChange={event=>setPlanPrice(event.target.value)}/></label><div className="admin-field-row"><label>Concurrent contestants<input type="number" min="1" value={planContestants} onChange={event=>setPlanContestants(event.target.value)}/></label><label>Candidate attempts<input type="number" min="1" value={planAttempts} onChange={event=>setPlanAttempts(event.target.value)}/></label></div><div className="admin-field-row"><label>AI request allowance<input type="number" min="0" value={planAi} placeholder="Not configured" onChange={event=>setPlanAi(event.target.value)}/></label><label>Storage limit (bytes)<input type="number" min="0" value={planStorage} placeholder="Not configured" onChange={event=>setPlanStorage(event.target.value)}/></label></div><div className="admin-field-row"><label>Validity in days<input type="number" min="1" value={planValidity} placeholder="No default" onChange={event=>setPlanValidity(event.target.value)}/></label><label>Contest limit<input type="number" min="1" value={planContests} placeholder="No default" onChange={event=>setPlanContests(event.target.value)}/></label></div><label className="assessment-check"><input type="checkbox" checked={planEnabled} onChange={event=>setPlanEnabled(event.target.checked)}/> Plan is available</label><label>Reason for plan update<textarea required minLength={3} value={planReason} onChange={event=>setPlanReason(event.target.value)}/></label><button className="secondary">Save plan configuration</button></form>
    {selectedAdminSubscription?.id&&<section className="panel admin-card"><h2>Subscription history</h2>{planHistory.length?<div className="subscription-history">{planHistory.map(item=><article key={item.id}><strong>{item.actor_handle||'System'} · {item.reason}</strong><small>{new Date(item.created_at).toLocaleString()}</small><details><summary>Previous and updated values</summary><pre>{JSON.stringify({previous:item.previous_values,updated:item.updated_values},null,2)}</pre></details></article>)}</div>:<p className="empty">No modifications recorded.</p>}<h3>Manual payments</h3>{paymentHistory.length?<div className="subscription-history">{paymentHistory.map(item=><article key={item.id}><strong>{money(item.amount_inr)} · {item.transaction_reference}</strong><small>{new Date(item.received_at).toLocaleString()} · recorded by {item.actor_handle}</small>{item.notes&&<p>{item.notes}</p>}</article>)}</div>:<p className="empty">No payments recorded.</p>}</section>}
        <SalesContact label="Business contact"/>
      </div>
    </details>
  </div>;
}
