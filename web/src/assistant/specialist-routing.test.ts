import { afterEach, describe, expect, it, vi } from 'vitest';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { intelligence, productionGeminiOptions, quotaDay } from '../../agent/intelligence';
import { reportRoute, validatedSpecialists } from '../../agent/specialist-routing';
import { SPECIALIST_MODELS, type SpecialistModel } from '../../agent/specialist-contracts';
import { dailySyntheticCase } from '../../agent/daily-comparison';
import { parseGemmaReview, syntheticGemmaFacts } from '../../agent/gemma-review';

const dirs:string[]=[];
function dir(){const d=mkdtempSync(join(tmpdir(),'tm-specialist-route-'));dirs.push(d);return d;}
function receipt(d:string,model:SpecialistModel,day=quotaDay(),valid=true){writeFileSync(join(d,`specialist-${day}-${model}.json`),JSON.stringify({model,role:SPECIALIST_MODELS[model],contract:2,quotaDay:day,syntheticOnly:true,modelCalls:1,valid,status:valid?'validated':'failed',providerStatus:valid?'ok':'invalid'}));}
const enabled={allowGeminiReports:true,allowSpecialistReports:true,dailyLimit:6};
const reply=()=>new Response(JSON.stringify({output_text:'{"summary":"Avance evaluable","actions":["Revisa prioridades"]}'}),{status:200});
afterEach(()=>{vi.unstubAllGlobals();for(const d of dirs.splice(0))rmSync(d,{recursive:true,force:true});});

describe('validated specialist production routes',()=>{
  it('rejects outdated Gemma receipts and fabricated aggregate outputs',()=>{
    const d=dir(),day=quotaDay(),model='gemma-4-26b-a4b-it';
    writeFileSync(join(d,`specialist-${day}-${model}.json`),JSON.stringify({model,role:'aggregation',quotaDay:day,syntheticOnly:true,modelCalls:1,valid:true,status:'validated',providerStatus:'ok'}));
    expect(validatedSpecialists(d,day)).toEqual([]);
    const result=(value:unknown)=>parseGemmaReview({output_text:JSON.stringify(value)},syntheticGemmaFacts);
    expect(()=>result({tasksRemaining:3,habitsRemaining:2,priorities:['tasks','habits','focus']})).toThrow();
    expect(()=>result({tasksRemaining:2,habitsRemaining:2,priorities:['tasks','tasks','focus']})).toThrow();
    expect(result({tasksRemaining:2,habitsRemaining:2,priorities:['focus','tasks','habits']}).actions[0]).toContain('enfoque');
  });
  it('rejects expired, failed and future receipts',()=>{
    const d=dir();receipt(d,'gemma-4-26b-a4b-it');receipt(d,'gemini-helium',quotaDay(),false);receipt(d,'gemini-3.8-flash','2020-01-01');receipt(d,'gemini-4-hydrogen','2099-01-01');
    expect(validatedSpecialists(d,quotaDay())).toEqual(['gemma-4-26b-a4b-it']);
    expect(reportRoute('weekly',validatedSpecialists(d,quotaDay()),true)).toEqual(['gemini-3.5-flash-lite','gemini-3.1-flash-lite']);
  });
  it('uses validated Flash 3.6 as daily alternative and advanced fallback',()=>{
    const validated=['gemini-3.6-flash','gemini-helium','gemini-4-hydrogen'];
    expect(reportRoute('daily',validated,true)).toEqual(['gemini-3.6-flash','gemini-3.5-flash-lite']);
    expect(reportRoute('weekly',validated,true)).toEqual(['gemini-helium','gemini-3.6-flash']);
    expect(reportRoute('monthly',validated,true)).toEqual(['gemini-4-hydrogen','gemini-3.6-flash']);
  });
  it.each([['daily','gemma-4-26b-a4b-it'],['weekly','gemini-3.8-flash'],['monthly','gemini-4-hydrogen']] as const)('uses one validated specialist for %s',async(cadence,model)=>{
    const d=dir();receipt(d,model);const fetcher=vi.fn(async(_url:string,_init:RequestInit)=>model.startsWith("gemma-")?new Response(JSON.stringify({output_text:JSON.stringify({tasksRemaining:2,habitsRemaining:1,priorities:["habits","tasks"]})})):reply());vi.stubGlobal('fetch',fetcher);
    const r={...dailySyntheticCase(),cadence,id:cadence+"-2026-01-05"};r.evidence[0].alias='PRIVATE-ALIAS';
    const ai=intelligence(d,'fixture',productionGeminiOptions(enabled),'fake');
    expect((await ai.review(r)).variants.map(v=>v.model)).toEqual([model]);expect(fetcher).toHaveBeenCalledTimes(1);
    const body=JSON.parse(String(fetcher.mock.calls[0][1].body));expect(JSON.stringify(body)).not.toMatch(/PRIVATE-ALIAS|fake-a|journal|money/);
    if(model==='gemini-4-hydrogen')expect(body.store).toBe(false);
    expect(ai.meter().calls).toBe(1);
  });
  it('keeps Lite when opt-in is absent or specialist not validated',async()=>{
    const d=dir();receipt(d,'gemma-4-26b-a4b-it');const fetcher=vi.fn(async()=>reply());vi.stubGlobal('fetch',fetcher);
    const ai=intelligence(d,'fixture',productionGeminiOptions({allowGeminiReports:true}),'fake');
    expect((await ai.review({...dailySyntheticCase(),id:"daily-2026-01-05"})).variants[0].model).toBe('gemini-3.5-flash-lite');
  });
  it('uses Lite once after a transient specialist failure; never on quota or incomplete coverage',async()=>{
    const d=dir();receipt(d,'gemma-4-26b-a4b-it');const fetcher=vi.fn(async(url:string)=>url.includes('gemma')?new Response('{}',{status:503}):reply());vi.stubGlobal('fetch',fetcher);
    const ai=intelligence(d,'fixture',productionGeminiOptions(enabled),'fake');
    expect((await ai.review({...dailySyntheticCase(),id:"daily-2026-01-05"})).variants[0].model).toBe('gemini-3.5-flash-lite');expect(fetcher).toHaveBeenCalledTimes(2);
    await ai.review({...dailySyntheticCase(),coverage:'partial'});expect(fetcher).toHaveBeenCalledTimes(2);
    const d2=dir();receipt(d2,'gemma-4-26b-a4b-it');const denied=vi.fn(async()=>new Response('{}',{status:429}));vi.stubGlobal('fetch',denied);
    expect((await intelligence(d2,'fixture',productionGeminiOptions(enabled),'fake').review({...dailySyntheticCase(),id:"daily-2026-01-05"})).variants).toEqual([]);expect(denied).toHaveBeenCalledTimes(1);
  });
});
