import { existsSync, readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import type { Report } from '../src/assistant/engine.ts';
import { networkStatus, safeHttpStatus } from './gemini-diagnostics.ts';

export const ANTIGRAVITY = 'antigravity-preview-09-2026';
export const AUDIT_CONTRACT = 1;
export const TOKEN_LIMIT = 4000;
type Facts = {planned:number; completed:number; missed:number; habitsCompleted:number; habitsEligible:number; focusMinutes:number};
const actions = {
  tasks_gap: 'Revisar las tareas que no se completaron a tiempo.',
  habit_gap: 'Revisar los compromisos de habitos evaluables pendientes.',
  focus_gap: 'Planificar un bloque de enfoque para el siguiente periodo.'
} as const;
type Flag = keyof typeof actions;
export const syntheticFacts: Facts = {planned:5,completed:3,missed:2,habitsCompleted:1,habitsEligible:3,focusMinutes:0};
const natural = (n:unknown): n is number => typeof n==='number' && Number.isSafeInteger(n) && n>=0;
function validFacts(f:Facts) {
  return Object.values(f).every(natural)&&f.completed+f.missed===f.planned&&f.habitsCompleted<=f.habitsEligible;
}
function flags(f:Facts):Flag[] {
  if(!validFacts(f))throw Error('INVALID_AUDIT_FACTS');
  return [...(f.missed>0?['tasks_gap']:[]),...(f.habitsCompleted<f.habitsEligible?['habit_gap']:[]),...(f.focusMinutes===0?['focus_gap']:[])] as Flag[];
}
export function auditFacts(r:Report):Facts|undefined {
  if(r.cadence!=='weekly'||r.phase!=='final'||r.coverage!=='complete'||r.metrics.tasks.unknown!==0||!Array.isArray(r.evidence))return;
  if(!r.evidence.every(e=>e.unknown===0&&natural(e.completed)&&natural(e.eligible)&&e.completed<=e.eligible)||!natural(r.metrics.focusSeconds))return;
  const {planned,completed,missed}=r.metrics.tasks;
  const f={planned,completed,missed,habitsCompleted:r.evidence.reduce((n,e)=>n+e.completed,0),habitsEligible:r.evidence.reduce((n,e)=>n+e.eligible,0),focusMinutes:Math.round(r.metrics.focusSeconds/60)};
  return validFacts(f)?f:undefined;
}
export function auditRequest(f:Facts) {
  flags(f);
  // Nonempty tools list replaces the default web/search/code tools. This
  // placeholder has no implementation and its call is never fulfilled.
  return {agent:ANTIGRAVITY,environment:'remote',background:true,store:true,
    agent_config:{type:'antigravity',max_total_tokens:TOKEN_LIMIT},
    tools:[{type:'function',name:'unavailable',description:'Unavailable. Do not call this function.',parameters:{type:'object',properties:{}}}],
    input:'Audit only the provided aggregate facts. Never access tools, files or the internet. Return final JSON only: {"findings":[],"priorities":[]}. Include tasks_gap iff missed > 0, habit_gap iff habitsCompleted < habitsEligible, focus_gap iff focusMinutes = 0. Priorities must be a permutation of findings, ordered by practical priority. Do not invent other codes. Facts: '+JSON.stringify(f)};
}
export function parseAudit(x:any,f:Facts):string {
  if(x?.status!=='completed')throw Error('invalid');
  if([...(Array.isArray(x.steps)?x.steps:[]),...(Array.isArray(x.outputs)?x.outputs:[])].some((p:any)=>typeof p?.type==='string'&&/function_call|tool_call|code_execution|google_search|url_context/.test(p.type)))throw Error('invalid');
  const output=x.output_text??x.outputs?.filter((p:any)=>p.type==='text').map((p:any)=>p.text).join('')??x.steps?.filter((s:any)=>s.type==='model_output').at(-1)?.content?.filter((p:any)=>p.type==='text').map((p:any)=>p.text).join('');
  if(typeof output!=='string'||output.length>1000)throw Error('invalid');
  const v=JSON.parse(output.trim().replace(/^\x60{3}(json)?\s*|\x60{3}$/g,''));
  const expected=flags(f);
  const matches=(a:unknown):a is Flag[]=>Array.isArray(a)&&a.length===expected.length&&new Set(a).size===expected.length&&a.every(k=>expected.includes(k));
  if(!v||Object.keys(v).sort().join(',')!=='findings,priorities'||!matches(v.findings)||!matches(v.priorities))throw Error('invalid');
  return v.priorities.length?v.priorities.map((k:Flag)=>actions[k]).join(' '):'No se detectaron brechas en los indicadores evaluados.';
}
export function auditValidated(dir:string,day:string) {
  try {
    // Only explicitly successful synthetic receipts, fresh for 30 days.
    for(let i=0;i<30;i++){
      const d=new Date(Date.parse(day+'T00:00Z')-i*86400000).toISOString().slice(0,10);
      const path=resolve(dir,'antigravity-'+d+'.json');
      if(!existsSync(path))continue;
      const r=JSON.parse(readFileSync(path,'utf8'));
      if(r.contract===AUDIT_CONTRACT&&r.day===d&&r.model===ANTIGRAVITY&&r.syntheticOnly===true&&r.status==='validated'&&r.modelCalls===1)return true;
    }
  }catch { /* fail closed */ }
  return false;
}
type Outcome={response?:any;status:string;polls:number;cancelled:boolean;unconfirmed:boolean};
export async function runAntigravity(key:string,body:object,options:{request?:typeof fetch;pause?:(ms:number)=>Promise<void>;timeoutMs?:number}={}):Promise<Outcome>{
  const request=options.request??fetch, pause=options.pause??(ms=>new Promise<void>(r=>setTimeout(r,ms)));
  const url='https://generativelanguage.googleapis.com/v1beta/interactions';
  const deadline=Date.now()+(options.timeoutMs??75000);
  const headers={'Content-Type':'application/json','x-goog-api-key':key,'Api-Revision':'2026-05-20'};
  let id:string|undefined,polls=0;
  const status=(s:string,unconfirmed=false):Outcome=>({status:s,polls,cancelled:false,unconfirmed});
  async function cancel(s:string):Promise<Outcome>{
    if(!id)return status(s,true);
    try{
      const res=await request(url+'/'+encodeURIComponent(id)+':cancel',{method:'POST',headers,redirect:'error',signal:AbortSignal.timeout(10000)});
      const cancelled=res.ok&&(await res.json() as any)?.status==='cancelled';
      return {...status(s,!cancelled),cancelled};
    }catch{return status(s,true);}
  }
  try {
    const res=await request(url,{method:'POST',headers,redirect:'error',body:JSON.stringify(body),signal:AbortSignal.timeout(15000)});
    if(!res.ok)return status(await safeHttpStatus(res),res.status>=500);
    let x=await res.json() as any;
    if(typeof x?.id==='string'&&/^[\w-]{1,200}$/.test(x.id))id=x.id;
    for(;;){
      if(x?.status==='completed')return {...status('ok'),response:x};
      if(['failed','cancelled','incomplete'].includes(x?.status))return status('invalid');
      if(!['in_progress','queued','pending'].includes(x?.status))return cancel('invalid');
      if(!id||polls>=8||Date.now()+5000>=deadline)return cancel('network:timeout');
      await pause(5000);
      const remaining=deadline-Date.now();
      if(remaining<=0)return cancel('network:timeout');
      polls++;
      const next=await request(url+'/'+encodeURIComponent(id),{method:'GET',headers,redirect:'error',signal:AbortSignal.timeout(Math.min(10000,remaining))});
      if(!next.ok)return cancel(await safeHttpStatus(next));
      x=await next.json();
    }
  }catch(e){return id?cancel(networkStatus(e)):status(networkStatus(e),true);}
}
