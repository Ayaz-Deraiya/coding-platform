import { createRoot } from 'react-dom/client';
import './style.css';
import './theme.css';
import { PreferencesProvider } from './preferences';
import CandidateAiInterview from './CandidateAiInterview';

const base=(import.meta.env.VITE_API_URL || '/api/v1').replace(/\/+$/, '');

async function candidateApi(path:string,options:RequestInit={}) {
  const headers=new Headers(options.headers);
  if(options.body)headers.set('Content-Type','application/json');
  const response=await fetch(base+path,{...options,headers,cache:'no-store',credentials:'omit'});
  if(response.status===204)return null;
  const result=await response.json().catch(()=>null);
  if(!response.ok)throw new Error(result?.message||result?.error||'Unable to reach the interview. Check your connection.');
  if(result===null)throw new Error('The interview returned an empty response. Please retry.');
  return result;
}

document.title='AI interview · Online Judge';
createRoot(document.getElementById('root')!).render(
  <PreferencesProvider>
    <main className="candidate-entry">
      <a className="candidate-brand" href="/" target="_blank" rel="noreferrer"><img alt="" src="/brand-mark.svg" width="26" height="26"/>Online Judge</a>
      <CandidateAiInterview api={candidateApi} token={location.hash.slice(1)}/>
    </main>
  </PreferencesProvider>
);
