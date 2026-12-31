import { useEffect, useRef, useState } from 'react';

type Plan={plan_key:string;display_name:string;monthly_price_inr:number|string|null;contestant_limit:number|null;candidate_attempt_limit:number|null;ai_request_limit:number|null;storage_limit_bytes:number|null;validity_days:number|null;contest_limit:number|null};
type Api=(path:string,options?:RequestInit)=>Promise<any>;
const EMAIL='onlinejudgebusiness@gmail.com';
const PHONE='+91 9099046674';
const money=(value:number|string|null)=>value==null?'Custom':`₹${Number(value).toLocaleString('en-IN')}`;

export default function PricingPage({api,contactOnly=false}:{api:Api;contactOnly?:boolean}) {
  const [plans,setPlans]=useState<Plan[]>([]);
  const [error,setError]=useState('');
  const apiRef=useRef(api);
  apiRef.current=api;
  useEffect(()=>{let live=true;void apiRef.current('/subscriptions/plans').then(result=>{if(live)setPlans(result);}).catch(reason=>{if(live)setError(reason instanceof Error?reason.message:String(reason));});return()=>{live=false;};},[]);
  return <div className="pricing-page">
    {contactOnly?<section className="panel pricing-contact-hero"><span className="admin-kicker">CONTACT US</span><h2>Talk to our business team</h2><p>We will help your organization choose a plan, arrange a manual subscription activation, and answer questions about upgrades and renewals.</p><div className="pricing-contact-links"><a href={`mailto:${EMAIL}`}><span>Email</span><strong>{EMAIL}</strong></a><a href={`tel:${PHONE.replaceAll(' ','')}`}><span>Phone</span><strong>{PHONE}</strong></a></div><a className="primary" href={`mailto:${EMAIL}?subject=${encodeURIComponent('Online Judge subscription enquiry')}`}>Contact Sales</a></section>:<>
      <section className="panel pricing-intro"><span className="admin-kicker">PLANS FOR EVERY TEAM</span><h2>Simple, manual subscription plans</h2><p>Pick a plan for your organization. Our team will help with activation, renewals and enterprise requirements.</p></section>
      {error&&<div className="message" role="alert">Pricing information could not be loaded: {error}</div>}
      {!plans.length&&!error&&<section className="panel empty">Loading plans…</section>}
      <section className="pricing-grid">{plans.map(plan=><article className="panel pricing-card" key={plan.plan_key}><span className="admin-kicker">{plan.plan_key==='TRIAL'?'NO-COST TRIAL':plan.plan_key==='ENTERPRISE'?'CUSTOM SOLUTION':'MONTHLY PLAN'}</span><h3>{plan.display_name}</h3><strong className="pricing-amount">{money(plan.monthly_price_inr)}{plan.monthly_price_inr!=null&&plan.plan_key!=='TRIAL'&&<small> / month</small>}</strong><ul><li><strong>{plan.contestant_limit??'Custom'}</strong> concurrent contestants</li><li><strong>{plan.candidate_attempt_limit??'Custom'}</strong> candidate attempts</li>{plan.validity_days&&<li>{plan.validity_days} days validity</li>}{plan.contest_limit&&<li>Up to {plan.contest_limit} contests</li>}{plan.plan_key==='TRIAL'&&<li>Trial ends after 30 days or 5 contests, whichever comes first</li>}<li>{plan.ai_request_limit==null?'AI allowance set by Super Admin':`${plan.ai_request_limit.toLocaleString()} AI requests`}</li><li>{plan.storage_limit_bytes==null?'Storage allowance set by Super Admin':`${(plan.storage_limit_bytes/1024/1024).toLocaleString()} MB storage`}</li></ul><a className="secondary" href={`mailto:${EMAIL}?subject=${encodeURIComponent(`${plan.display_name} subscription enquiry`)}`}>{plan.plan_key==='ENTERPRISE'?'Contact for Enterprise Plan':'Contact Sales'}</a></article>)}</section>
      <section className="panel pricing-contact-note"><h3>How to purchase, upgrade or renew</h3><p>To purchase, upgrade or renew a subscription, please contact our business team. Our team will assist you in selecting and activating the appropriate plan for your organization.</p><div className="pricing-contact-links"><a href={`mailto:${EMAIL}`}><span>Email</span><strong>{EMAIL}</strong></a><a href={`tel:${PHONE.replaceAll(' ','')}`}><span>Phone</span><strong>{PHONE}</strong></a></div></section>
    </>}
  </div>;
}
