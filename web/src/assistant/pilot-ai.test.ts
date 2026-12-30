import { afterEach, describe, expect, it, vi } from 'vitest';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { aiPilotBudget, reviewPrimaryPilot, routedPilotBudget, reviewRoutedPilot } from '../../agent/pilot-ai';
import { dailySyntheticCase } from '../../agent/daily-comparison';
import { quotaDay } from '../../agent/intelligence';

const dirs: string[] = [];
const day = '2026-01-05';
const key = 'fictional-test-key-0000000000';
function dir(calls = 3) {
  const p = mkdtempSync(join(tmpdir(), 'tm-ai-pilot-')); dirs.push(p);
  writeFileSync(join(p,'meter.json'), JSON.stringify({ day: quotaDay(), calls, models: { 'gemini-3.5-flash-lite': { calls, valid: calls, input: 0, output: 0, ms: 0, limited: 0, last: 'ok' } }, history: [] }));
  return p;
}
afterEach(() => { vi.unstubAllGlobals(); for (const p of dirs.splice(0)) rmSync(p,{recursive:true,force:true}); });

describe('authorized primary-model pilot adapter', () => {
  it('sends only the closed numeric aggregate context and spends precisely one request', async () => {
    const p = dir(); const r = dailySyntheticCase();
    r.summary = 'PRIVATE-NOTE'; r.evidence[0].alias = 'PRIVATE-NAME'; r.evidence[0].habitId = 'PRIVATE-ID';
    r.metrics.money = { COP: { incomeMinor: '123456789', expenseMinor: '999', netMinor: '123455790' } };
    const fetch = vi.fn(async (_url: string, _init?: RequestInit) => ({ ok: true, json: async () => ({ output_text: '{"summary":"Buen avance","actions":["Revisa prioridades"]}' }) }));
    vi.stubGlobal('fetch', fetch);
    const result = await reviewPrimaryPilot(p, { dailyLimit: 6 }, key, day, r);
    expect(result.modelCalls).toBe(1); expect(result.analysis.variants).toHaveLength(1); expect(fetch).toHaveBeenCalledTimes(1);
    const [url, init] = fetch.mock.calls[0];
    expect(url).toBe('https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent');
    expect(String(init?.body)).not.toMatch(/PRIVATE|123456789|COP|journal|2026-01-05|fake-a/);
    expect(String(init?.body)).toContain('focusMinutes');
    expect(aiPilotBudget(p, { dailyLimit: 6 }, day)).toMatchObject({ ready: false, used: 4, reason: 'pilot-ai-already-reserved' });
    expect(readFileSync(join(p,`ai-pilot-${day}.json`),'utf8')).not.toMatch(/PRIVATE|123456789|fictional-test-key/);
    await expect(reviewPrimaryPilot(p, { dailyLimit: 6 }, key, day, dailySyntheticCase())).rejects.toThrow('PILOT_AI_NOT_READY');
    expect(fetch).toHaveBeenCalledTimes(1);
  });
  it('fails closed for incomplete data, no budget, and malformed key without network', async () => {
    const fetch = vi.fn(); vi.stubGlobal('fetch', fetch);
    await expect(reviewPrimaryPilot(dir(), { dailyLimit: 6 }, key, day, { ...dailySyntheticCase(), coverage: 'partial' })).rejects.toThrow('PILOT_AI_PARTIAL');
    await expect(reviewPrimaryPilot(dir(6), { dailyLimit: 6 }, key, day, dailySyntheticCase())).rejects.toThrow('PILOT_AI_NOT_READY');
    await expect(reviewPrimaryPilot(dir(), { dailyLimit: 6 }, 'invalid', day, dailySyntheticCase())).rejects.toThrow('PILOT_AI_INVALID_KEY');
    expect(fetch).not.toHaveBeenCalled();
  });
  it('counts provider failure and does not retry, preserving the local report', async () => {
    const p = dir(); const r = dailySyntheticCase();
    const fetch = vi.fn(async () => ({ ok: false, status: 503, json: async () => ({}) })); vi.stubGlobal('fetch', fetch);
    const result = await reviewPrimaryPilot(p, { dailyLimit: 6 }, key, day, r);
    expect(result.modelCalls).toBe(1); expect(result.analysis.variants).toEqual([]); expect(r.narrativeSource).toBe('template');
    expect(fetch).toHaveBeenCalledTimes(1); expect(aiPilotBudget(p, { dailyLimit: 6 }, day).ready).toBe(false);
  });
  it('accepts explicit single-unknown partial coverage without leaking identifiers or treating unknowns as failures', async () => {
    const p = dir(), r = dailySyntheticCase();
    r.coverage = 'partial'; r.evidence[0] = { ...r.evidence[0], habitId: 'PRIVATE-ID', alias: 'PRIVATE-NAME', completed: 0, eligible: 0, unknown: 1 };
    const fetch = vi.fn(async (_url: string, _init?: RequestInit) => ({ ok: true, json: async () => ({ output_text: '{"summary":"Hay datos pendientes de verificar","actions":[]}' }) }));
    vi.stubGlobal('fetch', fetch);
    await expect(reviewPrimaryPilot(p, { dailyLimit: 6 }, key, day, r)).rejects.toThrow('PILOT_AI_PARTIAL');
    expect(fetch).not.toHaveBeenCalled();
    await expect(reviewPrimaryPilot(p, { dailyLimit: 6 }, key, day, r, true)).resolves.toMatchObject({ modelCalls: 1 });
    const body = String(fetch.mock.calls[0][1]?.body);
    expect(body).not.toMatch(/PRIVATE|journal|money/);
    expect(body).toContain('\\"coverage\\":\\"partial\\"');
    expect(body).toContain('\\"completed\\":0,\\"eligible\\":0,\\"unknown\\":1');
    expect(aiPilotBudget(p, { dailyLimit: 6 }, day)).toMatchObject({ ready: false, used: 4 });
  });
});

describe('authorized routed-model pilot adapter',()=>{
  it('sends only combined evaluable totals for the precisely authorized partial date',async()=>{
    const p=dir(4),date='2026-12-25',r=dailySyntheticCase();
    r.periodStart=date;r.periodEnd=date;r.coverage='partial';
    r.evidence.push(...[1,2,3].map(i=>({...r.evidence[0],habitId:`PRIVATE-${i}`,alias:`PRIVATE-${i}`,eligible:0,completed:0,unknown:1})));
    r.comparison={previousPeriod:'2026-12-24',focusSecondsDelta:60,writingDaysDelta:1,habitRatePointsDelta:25,netDeltaByCurrency:{}};
    const request=vi.fn(async(url:string,_init:RequestInit)=>url.includes('3.5-flash-lite')?new Response('{}',{status:503}):new Response(JSON.stringify({output_text:'{"summary":"Datos parciales evaluables","actions":[]}'}),{status:200}));vi.stubGlobal('fetch',request);
    await expect(reviewRoutedPilot(p,{dailyLimit:6},key,date,r)).rejects.toThrow('PILOT_AI_PARTIAL');
    expect(request).not.toHaveBeenCalled();
    const result=await reviewRoutedPilot(p,{dailyLimit:6},key,date,r,true);
    expect(result.modelCalls).toBe(2);expect(result.analysis.variants[0].model).toBe('gemini-3.1-flash-lite');
    for(const [,init] of request.mock.calls){const prompt=JSON.parse(String(init.body)).contents[0].parts[0].text;const ctx=JSON.parse(prompt.slice(prompt.indexOf('{')));expect(ctx.habits).toEqual([{completed:1,eligible:2,unknown:3}]);expect(ctx.habitDelta).toBeUndefined();expect(prompt).not.toMatch(/PRIVATE-|fake-a|journal|money|2026-12-25/);}
    expect(routedPilotBudget(p,{dailyLimit:6},date).ready).toBe(false);
  });
  it('rejects an altered partial count, unknown task, wrong date or provisional phase without requests',async()=>{
    const date='2026-12-25',r=dailySyntheticCase();r.periodStart=date;r.periodEnd=date;r.coverage='partial';
    r.evidence.push(...[1,2,3].map(()=>({...r.evidence[0],eligible:0,completed:0,unknown:1})));
    const request=vi.fn();vi.stubGlobal('fetch',request);
    for(const candidate of [{...r,evidence:r.evidence.slice(0,-1)},{...r,metrics:{...r.metrics,tasks:{...r.metrics.tasks,unknown:1}}},{...r,periodStart:'2026-12-24',periodEnd:'2026-12-24'},{...r,phase:'provisional' as const}]) await expect(reviewRoutedPilot(dir(4),{dailyLimit:6},key,candidate.periodStart,candidate,true)).rejects.toThrow('PILOT_AI_PARTIAL');
    expect(request).not.toHaveBeenCalled();
  });
  it('uses the primary and fallback only after a recoverable failure, reserves both and blocks the legacy pilot',async()=>{
    const p=dir(4);const r=dailySyntheticCase();r.evidence[0].alias='PRIVATE-NAME';
    const request=vi.fn(async(url:string,_init:RequestInit)=>url.includes('3.5-flash-lite')?new Response('{}',{status:503}):new Response(JSON.stringify({output_text:'{"summary":"Avance evaluable","actions":[]}'}),{status:200}));
    vi.stubGlobal('fetch',request);
    const result=await reviewRoutedPilot(p,{dailyLimit:6},key,day,r);
    expect(result.modelCalls).toBe(2);expect(result.analysis.variants[0].model).toBe('gemini-3.1-flash-lite');
    expect(request).toHaveBeenCalledTimes(2);expect(JSON.stringify(request.mock.calls.map(c=>c[1].body))).not.toContain('PRIVATE-NAME');
    expect(aiPilotBudget(p,{dailyLimit:6},day).ready).toBe(false);expect(routedPilotBudget(p,{dailyLimit:6},day).ready).toBe(false);
    await expect(reviewRoutedPilot(p,{dailyLimit:6},key,day,dailySyntheticCase())).rejects.toThrow('PILOT_AI_NOT_READY');
    expect(request).toHaveBeenCalledTimes(2);
  });
  it('requires space for two requests and complete final evidence before contacting either model',async()=>{
    const request=vi.fn();vi.stubGlobal('fetch',request);
    await expect(reviewRoutedPilot(dir(5),{dailyLimit:6},key,day,dailySyntheticCase())).rejects.toThrow('PILOT_AI_NOT_READY');
    await expect(reviewRoutedPilot(dir(4),{dailyLimit:6},key,day,{...dailySyntheticCase(),coverage:'partial'})).rejects.toThrow('PILOT_AI_PARTIAL');
    expect(request).not.toHaveBeenCalled();
  });
  it('does not force a backup request after a valid primary response',async()=>{
    const p=dir(4);const request=vi.fn(async()=>new Response(JSON.stringify({output_text:'{"summary":"Avance evaluable","actions":[]}'}),{status:200}));vi.stubGlobal('fetch',request);
    expect(await reviewRoutedPilot(p,{dailyLimit:6},key,day,dailySyntheticCase())).toMatchObject({modelCalls:1,analysis:{variants:[{model:'gemini-3.5-flash-lite'}]}});
    expect(request).toHaveBeenCalledTimes(1);
  });
});
