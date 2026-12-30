import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { isDeepStrictEqual } from 'node:util';
import { doc, getDocFromServer, runTransaction, serverTimestamp, type Firestore } from 'firebase/firestore';
import { quotaDay } from './intelligence.ts';
import { SPECIALIST_MODELS } from './specialist-contracts.ts';

const models = new Set(['gemini-3.5-flash-lite','gemini-3.1-flash-lite','gemini-3.8-flash','gemini-helium','gemini-4-hydrogen','gemini-embedding-2','antigravity-preview-09-2026','ollama',...Object.keys(SPECIALIST_MODELS)]);
const fields = ['calls','valid','input','output','ms','limited'] as const;
type Counter = Record<typeof fields[number], number> & { last: string };
type Day = {day:string;calls:number;valid:number;tokens:number};
export type MeterSnapshot = {day:string;cap:number;calls:number;models:Record<string,Counter>;history:Day[]};
const natural = (x: unknown): number => { if(typeof x !== 'number' || !Number.isSafeInteger(x) || x < 0) throw Error('METER_INVALID'); return x; };
function object(x: unknown): Record<string,unknown> { if(!x || typeof x !== 'object' || Array.isArray(x)) throw Error('METER_INVALID'); return x as Record<string,unknown>; }
function day(x: unknown): string { if(typeof x !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(x) || !Number.isFinite(Date.parse(x+'T00:00Z')) || new Date(x+'T00:00Z').toISOString().slice(0,10)!==x) throw Error('METER_INVALID'); return x; }
function safeStatus(x: unknown): string {
  if(x==='ok'||x==='pending'||x==='invalid'||x==='') return x;
  if(typeof x==='string' && /^HTTP [1-5][0-9]{2}(?::[A-Z_]+)?$/.test(x)) return x.slice(0,8); // status only, never reason text
  if(typeof x==='string' && x.startsWith('network:')) return x==='network:timeout' ? 'network:timeout' : 'network:error';
  return 'unknown';
}

// A closed numeric allowlist. No credentials, prompts, source records, or raw
// provider error messages are ever included. No counter reset or local write.
export function sanitizeMeter(raw: unknown, configuredCap: unknown): MeterSnapshot {
  const r=object(raw), date=day(r.day), cap=natural(configuredCap), calls=natural(r.calls);
  if(cap>120) throw Error('METER_INVALID');
  const entries=Object.entries(object(r.models));
  const counters=Object.fromEntries(entries.map(([name,value])=>{
    if(!models.has(name)) throw Error('METER_INVALID');
    const m=object(value);
    const counter={...Object.fromEntries(fields.map(k=>[k,natural(m[k])])),last:safeStatus(m.last)} as Counter;
    if(counter.valid>counter.calls || counter.limited>counter.calls) throw Error('METER_INVALID');
    return [name,counter];
  }));
  if(Object.values(counters).reduce((s,m)=>s+m.calls,0)!==calls) throw Error('METER_INVALID');
  const historyRaw=r.history??[];
  if(!Array.isArray(historyRaw)||historyRaw.length>29) throw Error('METER_INVALID');
  const history:Day[]=historyRaw.map(value=>{const h=object(value); const item={day:day(h.day),calls:natural(h.calls),valid:natural(h.valid),tokens:natural(h.tokens)}; if(item.day>=date||item.valid>item.calls) throw Error('METER_INVALID'); return item;});
  if(new Set(history.map(h=>h.day)).size!==history.length) throw Error('METER_INVALID');
  history.sort((a,b)=>a.day.localeCompare(b.day));
  return {day:date,cap,calls,models:counters,history};
}
export function readMeterSnapshot(dir:string, cap:unknown, now=new Date()) {
  const snapshot=sanitizeMeter(JSON.parse(readFileSync(resolve(dir,'meter.json'),'utf8')),cap);
  if(snapshot.day!==quotaDay(now)) throw Error('METER_NOT_CURRENT');
  return snapshot;
}
const summary=(m:MeterSnapshot):Day=>({day:m.day,calls:m.calls,valid:Object.values(m.models).reduce((s,x)=>s+x.valid,0),tokens:Object.values(m.models).reduce((s,x)=>s+x.input+x.output,0)});

// Never replace a newer/different remote ledger with a smaller local ledger.
// Only publish a monotone extension of the same counters/history (or first sync).
export function assertMeterAdvance(local:MeterSnapshot, previous:unknown) {
  if(previous===undefined || previous===null) return;
  const p=object(previous), remote=sanitizeMeter(p,p.cap);
  if(remote.day>local.day) throw Error('METER_REMOTE_CONFLICT');
  if(remote.day===local.day) {
    for(const [name,m] of Object.entries(remote.models)) {
      const next=local.models[name];
      if(!next||fields.some(k=>next[k]<m[k])||(next.calls===m.calls&&fields.some(k=>next[k]!==m[k]))) throw Error('METER_REMOTE_CONFLICT');
    }
  }
  const cutoff=Date.parse(local.day)-29*86400000;
  for(const h of [...remote.history,...(remote.day<local.day?[summary(remote)]:[])]) {
    if(Date.parse(h.day)<cutoff) continue;
    if(!isDeepStrictEqual(local.history.find(x=>x.day===h.day),h)) throw Error('METER_REMOTE_CONFLICT');
  }
}

export async function syncMeter(db:Firestore, owner:string, dataset:unknown, snapshot:MeterSnapshot) {
  if(typeof dataset!=='string'||!dataset.trim()||dataset.includes('/')||dataset==='.'||dataset==='..') throw Error('METER_DATASET_CHANGED');
  const meta=doc(db,'users',owner,'meta','sync'), state=doc(db,'users',owner,'datasets',dataset,'agentState','current');
  const wrote=await runTransaction(db,async tx=>{
    const active=await tx.get(meta), prior=await tx.get(state);
    if(active.data()?.datasetId!==dataset) throw Error('METER_DATASET_CHANGED');
    const old=prior.data();
    if(typeof old?.leaseUntil==='number'&&old.leaseUntil>Date.now()) throw Error('METER_BUSY');
    if(snapshot.day!==quotaDay()) throw Error('METER_NOT_CURRENT');
    assertMeterAdvance(snapshot,old?.meter);
    if(isDeepStrictEqual(old?.meter,snapshot)) return false;
    tx.set(state,{meter:snapshot,meterSyncedAt:serverTimestamp()},{mergeFields:['meter','meterSyncedAt']});
    return true;
  });
  const remote=await getDocFromServer(state);
  if(!isDeepStrictEqual(remote.data()?.meter,snapshot)) throw Error('METER_VERIFY_FAILED');
  return {synced:true,wrote,day:snapshot.day,cap:snapshot.cap,calls:snapshot.calls,remaining:Math.max(0,snapshot.cap-snapshot.calls),modelCalls:0,reportsWritten:0};
}
