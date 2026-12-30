import { createCipheriv, createDecipheriv, createHash, randomBytes } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, renameSync, statSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import type { Report } from '../src/assistant/engine.ts';

const keyFile=(dir:string)=>resolve(dir,'memory-key.dpapi');
const dimension=768, maxEntries=180, maxFile=8*1024*1024;
const hash=(s:string)=>createHash('sha256').update(s).digest('hex');
type Entry={id:string;hash:string;vector:number[]};
const cadences=['daily','weekly','monthly'];
const validDay=(d:unknown):d is string=>typeof d==='string'&&/^\d{4}-\d{2}-\d{2}$/.test(d)&&Number.isFinite(Date.parse(d+'T00:00Z'))&&new Date(d+'T00:00Z').toISOString().slice(0,10)===d;
export function validVector(v:unknown):v is number[] {
  return Array.isArray(v)&&v.length===dimension&&v.every(n=>typeof n==='number'&&Number.isFinite(n)&&Math.abs(n)<=1e6)&&v.some(n=>n!==0);
}
function protect(input:Buffer,encrypt:boolean):Buffer {
  if(process.platform!=='win32')throw Error('MEMORY_DPAPI_WINDOWS_REQUIRED');
  const method=encrypt?'Protect':'Unprotect';
  const script=`$ErrorActionPreference='Stop'; Add-Type -AssemblyName System.Security; $b=[Convert]::FromBase64String([Console]::In.ReadToEnd()); $r=[System.Security.Cryptography.ProtectedData]::${method}($b,$null,[System.Security.Cryptography.DataProtectionScope]::CurrentUser); [Console]::Write([Convert]::ToBase64String($r))`;
  const out=execFileSync('powershell.exe',['-NoProfile','-NonInteractive','-Command',script],{input:input.toString('base64'),encoding:'utf8',windowsHide:true,stdio:['pipe','pipe','pipe'],timeout:15000});
  return Buffer.from(out.trim(),'base64');
}
export function loadMemoryKey(dir:string):Buffer {
  const path=keyFile(dir);if(statSync(path).size>8192)throw Error('MEMORY_KEY_INVALID');
  const key=protect(Buffer.from(readFileSync(path,'utf8').trim(),'base64'),false);
  if(key.length!==32)throw Error('MEMORY_KEY_INVALID');return key;
}
export function initializeMemoryKey(dir:string) {
  const path=keyFile(dir);
  if(!existsSync(path)) {
    const key=randomBytes(32);
    try {writeFileSync(path,protect(key,true).toString('base64'),{flag:'wx',mode:0o600});}
    finally {key.fill(0);}
  }
  loadMemoryKey(dir).fill(0);
}
export function memoryPayload(r:Report):string|null {
  const current=new Intl.DateTimeFormat('en-CA',{timeZone:'America/Bogota'}).format(new Date());
  if(!cadences.includes(r.cadence)||r.coverage!=='complete'||r.phase!=='final'||!validDay(r.periodStart)||!validDay(r.periodEnd)||r.periodStart>r.periodEnd||r.periodEnd>=current||r.id!==`${r.cadence}-${r.periodStart}`||!Array.isArray(r.evidence))return null;
  const count=(n:unknown)=>{if(typeof n!=='number'||!Number.isSafeInteger(n)||n<0)throw Error('MEMORY_INVALID');return n;};
  try {
    const tasks=r.metrics.tasks;
    const habits=r.evidence.reduce((a,e)=>({completed:count(a.completed+count(e.completed)),eligible:count(a.eligible+count(e.eligible)),unknown:count(a.unknown+count(e.unknown))}),{completed:0,eligible:0,unknown:0});
    if(habits.unknown!==0||habits.completed>habits.eligible||count(tasks.unknown??0)!==0||count(tasks.planned)!==count(tasks.completed)+count(tasks.missed))return null;
    return JSON.stringify({frequency:r.cadence,tasks:{planned:count(tasks.planned),completed:count(tasks.completed),missed:count(tasks.missed)},habits:{completed:habits.completed,eligible:habits.eligible},focusMinutes:Math.round(count(r.metrics.focusSeconds)/60)});
  } catch {return null;}
}
export function semanticMemory(dir:string,dataset:string,key:Buffer) {
  if(key.length!==32)throw Error('MEMORY_KEY_INVALID');
  const prefix=hash(dataset);
  const path=(cadence:string)=>resolve(dir,`${prefix}-${cadence}.memory-v1.enc`);
  const aad=(cadence:string)=>Buffer.from(`trackmaster-memory-v1:${prefix}:${cadence}`);
  function read(cadence:string):Entry[] {
    const file=path(cadence);if(!existsSync(file))return [];
    if(statSync(file).size>maxFile)throw Error('MEMORY_INVALID');
    const raw=readFileSync(file);if(raw.length<29||raw[0]!==1)throw Error('MEMORY_INVALID');
    const cipher=createDecipheriv('aes-256-gcm',key,raw.subarray(1,13));cipher.setAAD(aad(cadence));cipher.setAuthTag(raw.subarray(13,29));
    const decoded=JSON.parse(Buffer.concat([cipher.update(raw.subarray(29)),cipher.final()]).toString('utf8'));
    if(!Array.isArray(decoded)||decoded.length>maxEntries||decoded.some(e=>!e||typeof e.id!=='string'||!e.id.startsWith(cadence+'-')||!validDay(e.id.slice(cadence.length+1))||typeof e.hash!=='string'||!/^\w{64}$/.test(e.hash)||!validVector(e.vector))||new Set(decoded.map(e=>e.id)).size!==decoded.length)throw Error('MEMORY_INVALID');
    return decoded;
  }
  function write(cadence:string,entries:Entry[]) {
    const iv=randomBytes(12),cipher=createCipheriv('aes-256-gcm',key,iv);cipher.setAAD(aad(cadence));
    const ciphertext=Buffer.concat([cipher.update(JSON.stringify(entries),'utf8'),cipher.final()]);
    const file=path(cadence),temp=`${file}.${randomBytes(8).toString('hex')}.new`;
    writeFileSync(temp,Buffer.concat([Buffer.from([1]),iv,cipher.getAuthTag(),ciphertext]),{flag:'wx',mode:0o600});renameSync(temp,file);
  }
  return {
    status() {
      const counts:Record<string,number>={};
      try {for(const cadence of cadences)counts[cadence]=read(cadence).length;return {status:'ok',counts};}
      catch {return {status:'protected-index-unavailable',counts:{}};}
    },
    async index(r:Report,embed:(payload:string)=>Promise<number[]|undefined>) {
      const payload=memoryPayload(r);if(payload===null)return {status:'ineligible',related:[]};
      try {
        const entries=read(r.cadence),digest=hash(payload);
        const cached=entries.find(e=>e.hash===digest);
        const vector=cached?.vector??await embed(payload);
        if(!validVector(vector))return {status:'unavailable',related:[]};
        const norm=(v:number[])=>Math.hypot(...v);
        const related=entries.filter(e=>e.id<r.id).map(e=>({id:e.id,score:Math.max(-1,Math.min(1,e.vector.reduce((s,n,i)=>s+n*vector[i],0)/(norm(e.vector)*norm(vector))))})).filter(e=>Number.isFinite(e.score)&&e.score>=.75).sort((a,b)=>b.score-a.score).slice(0,3);
        if(!entries.some(e=>e.id===r.id&&e.hash===digest))write(r.cadence,[...entries.filter(e=>e.id!==r.id),{id:r.id,hash:digest,vector}].sort((a,b)=>a.id.localeCompare(b.id)).slice(-maxEntries));
        return {status:cached?'cached':'indexed',related};
      } catch {return {status:'protected-index-unavailable',related:[]};}
    }
  };
}
