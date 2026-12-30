import { afterEach, describe, expect, it, vi } from 'vitest';
import { mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { randomBytes } from 'node:crypto';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { memoryPayload, semanticMemory, validVector } from '../../agent/semantic-memory';
import { intelligence, productionGeminiOptions, quotaDay } from '../../agent/intelligence';
import { dailySyntheticCase } from '../../agent/daily-comparison';
import type { Report } from './engine';

const dirs:string[]=[];
function dir(){const d=mkdtempSync(join(tmpdir(),'tm-memory-'));dirs.push(d);return d;}
const key=randomBytes(32), vector=Array(768).fill(.1);
const enabled={allowGeminiReports:true,allowSemanticMemory:true,dailyLimit:6};
function row(day:string,focus=5400):Report {
  const r=dailySyntheticCase();r.id='daily-'+day;r.periodStart=day;r.periodEnd=day;r.metrics.focusSeconds=focus;r.evidence[0].alias='PRIVATE-NAME';return r;
}
function receipt(d:string) {const day=quotaDay();writeFileSync(join(d,`specialist-${day}-gemini-embedding-2.json`),JSON.stringify({model:'gemini-embedding-2',role:'embedding',quotaDay:day,syntheticOnly:true,modelCalls:1,valid:true,status:'validated',providerStatus:'ok'}));}
afterEach(()=>{vi.unstubAllGlobals();for(const d of dirs.splice(0))rmSync(d,{recursive:true,force:true});});

describe('encrypted semantic memory',()=>{
  it('sends only aggregate counts, never names, exact dates, ids, diary or finance',()=>{
    const r=row('2025-12-12');r.metrics.journalEntries=4;r.metrics.money={COP:{incomeMinor:'123456',expenseMinor:'789',netMinor:'123'}};
    const payload=memoryPayload(r)!;expect(payload).not.toMatch(/PRIVATE|fake-a|2025|journal|COP|123456|money/);
    expect(JSON.parse(payload)).toEqual({frequency:'daily',tasks:{planned:5,completed:3,missed:2},habits:{completed:1,eligible:2},focusMinutes:90});
    expect(memoryPayload({...r,coverage:'partial'})).toBeNull();expect(memoryPayload({...r,phase:'provisional'})).toBeNull();expect(memoryPayload({...r,id:'private'})).toBeNull();
    expect(memoryPayload({...r,metrics:{...r.metrics,tasks:{...r.metrics.tasks,unknown:1}}})).toBeNull();
    expect(memoryPayload({...r,metrics:{...r.metrics,tasks:{...r.metrics.tasks,missed:3}}})).toBeNull();
    expect(validVector(Array(768).fill(0))).toBe(false);expect(validVector([1,2])).toBe(false);
  });
  it('encrypts index, reuses identical vectors and retrieves only earlier periods in the same dataset',async()=>{
    const d=dir(),embed=vi.fn(async()=>vector),m=semanticMemory(d,'dataset-a',key);
    expect((await m.index(row('2025-12-10'),embed)).status).toBe('indexed');
    expect(await m.index(row('2025-12-12'),embed)).toMatchObject({status:'cached',related:[{id:'daily-2025-12-10'}]});
    expect(embed).toHaveBeenCalledTimes(1);
    expect(m.status()).toEqual({status:'ok',counts:{daily:2,weekly:0,monthly:0}});
    expect((await m.index(row('2025-12-09'),embed)).related).toEqual([]);
    const file=readdirSync(d).find(f=>f.endsWith('.enc'))!;expect(readFileSync(join(d,file)).toString('utf8')).not.toContain('daily-2025');
    expect((await semanticMemory(d,'dataset-b',key).index(row('2025-12-12'),embed)).related).toEqual([]);
    expect(embed).toHaveBeenCalledTimes(2);
    expect((await semanticMemory(d,'dataset-a',randomBytes(32)).index(row('2025-12-15'),embed)).status).toBe('protected-index-unavailable');
    expect(embed).toHaveBeenCalledTimes(2);
  });
  it('fails closed on tampering, without replacing storage or contacting the provider',async()=>{
    const d=dir(),embed=vi.fn(async()=>vector),m=semanticMemory(d,'dataset',key);await m.index(row('2025-12-10'),embed);
    const file=join(d,readdirSync(d)[0]);const bytes=readFileSync(file);bytes[bytes.length-1]^=1;writeFileSync(file,bytes);
    expect((await m.index(row('2025-12-11'),embed)).status).toBe('protected-index-unavailable');expect(embed).toHaveBeenCalledTimes(1);expect(readFileSync(file)).toEqual(bytes);
  });
  it('requires explicit consent, a protected key and validated embedding; review uses at most two calls',async()=>{
    const d=dir();receipt(d);
    const fetcher=vi.fn(async(url:string)=>new Response(JSON.stringify(url.endsWith(':embedContent')?{embedding:{values:vector}}:{output_text:'{"summary":"Avance evaluable","actions":[]}'}),{status:200}));vi.stubGlobal('fetch',fetcher);
    const blocked=intelligence(d,'dataset',productionGeminiOptions({allowGeminiReports:true}),'fake',key);expect((await blocked.indexMemory(row('2025-12-10'))).status).toBe('disabled');
    const noKey=intelligence(d,'dataset',productionGeminiOptions(enabled),'fake');expect((await noKey.indexMemory(row('2025-12-10'))).status).toBe('disabled');
    const noReceipt=intelligence(dir(),'dataset',productionGeminiOptions(enabled),'fake',key);expect((await noReceipt.indexMemory(row('2025-12-10'))).status).toBe('disabled');expect(fetcher).not.toHaveBeenCalled();
    const ai=intelligence(d,'dataset',productionGeminiOptions(enabled),'fake',key);
    expect((await ai.review(row('2025-12-10'))).variants).toHaveLength(1);expect(ai.count()).toBe(2);
    expect(fetcher.mock.calls.map(c=>c[0])).toEqual([expect.stringContaining(':generateContent'),expect.stringContaining(':embedContent')]);
    expect((await ai.indexMemory(row('2025-12-11'))).related).toEqual([expect.objectContaining({id:'daily-2025-12-10'})]);expect(ai.count()).toBe(2);
  });
  it('does not invoke embedding after a narrative fallback consumes both calls',async()=>{
    const d=dir();receipt(d);
    const fetcher=vi.fn(async(url:string)=>url.includes('3.5-flash-lite')?new Response('{}',{status:503}):new Response(JSON.stringify({output_text:'{"summary":"Avance evaluable","actions":[]}'})));vi.stubGlobal('fetch',fetcher);
    const ai=intelligence(d,'dataset',productionGeminiOptions(enabled),'fake',key);await ai.review(row('2025-12-10'));expect(ai.count()).toBe(2);expect(fetcher.mock.calls.every(c=>!c[0].includes(':embedContent'))).toBe(true);
  });
});
