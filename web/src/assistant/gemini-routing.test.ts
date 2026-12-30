import { afterEach, describe, expect, it, vi } from 'vitest';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { intelligence, productionGeminiOptions, quotaDay, VALIDATED_LITE_MODELS } from '../../agent/intelligence';
import { dailySyntheticCase } from '../../agent/daily-comparison';

const dirs:string[]=[];
function dir(used=0) {
  const path=mkdtempSync(join(tmpdir(),'tm-routing-'));dirs.push(path);
  writeFileSync(join(path,'meter.json'),JSON.stringify({day:quotaDay(),calls:used,models:used?{[VALIDATED_LITE_MODELS[0]]:{calls:used,valid:used,input:0,output:0,ms:0,limited:0,last:'ok'}}:{},history:[]}));
  return path;
}
const enabled={dailyLimit:6,allowGeminiReports:true};
const reply=()=>({ok:true,json:async()=>({candidates:[{content:{parts:[{text:'{"summary":"Avance evaluable","actions":["Revisa prioridades"]}'}]}}],usageMetadata:{promptTokenCount:12,candidatesTokenCount:8}})});
afterEach(()=>{vi.unstubAllGlobals();for(const d of dirs.splice(0))rmSync(d,{recursive:true,force:true});});

describe('validated Gemini routing for ordinary reports',()=>{
  it('requires an explicit opt-in, preserves the local narrative, and clamps the regular cap',async()=>{
    const request=vi.fn();vi.stubGlobal('fetch',request);
    const r=dailySyntheticCase();const original=r.summary;
    const ai=intelligence(dir(),'fixture',productionGeminiOptions({dailyLimit:100}),'fake');
    expect(ai.meter().cap).toBe(60);expect((await ai.review(r)).variants).toEqual([]);
    expect(r.summary).toBe(original);expect(ai.count()).toBe(0);expect(request).not.toHaveBeenCalled();
    expect(productionGeminiOptions({dailyLimit:'6',allowGeminiReports:'true'})).toMatchObject({dailyLimit:0,networkEnabled:false});
  });
  it.each(['daily','weekly','monthly'] as const)('uses only the validated primary for a successful %s report',async cadence=>{
    const request=vi.fn(async(_url:string,_init:RequestInit)=>reply());vi.stubGlobal('fetch',request);
    const ai=intelligence(dir(),'fixture',productionGeminiOptions(enabled),'fake');
    const r={...dailySyntheticCase(),cadence};r.evidence[0].alias='PRIVATE-NAME';
    expect((await ai.review(r)).variants.map(v=>v.model)).toEqual([VALIDATED_LITE_MODELS[0]]);
    expect(request).toHaveBeenCalledTimes(1);expect(r.narrativeSource).toBe('gemini');
    expect(String(request.mock.calls[0][1].body)).not.toMatch(/PRIVATE-NAME|fake-a|money|journal/);
  });
  it('tries the validated fallback once after a timeout and accounts for both attempts',async()=>{
    const request=vi.fn(async(url:string)=>{if(url.includes(VALIDATED_LITE_MODELS[0]))throw new DOMException('fixture','TimeoutError');return reply();});vi.stubGlobal('fetch',request);
    const ai=intelligence(dir(),'fixture',productionGeminiOptions(enabled),'fake');
    expect((await ai.review(dailySyntheticCase())).variants.map(v=>v.model)).toEqual([VALIDATED_LITE_MODELS[1]]);
    expect(ai.count()).toBe(2);expect(ai.meter().calls).toBe(2);expect(request).toHaveBeenCalledTimes(2);
  });
  it.each([401,403,429])('does not try another model or report after HTTP %s',async status=>{
    const request=vi.fn(async()=>new Response('{}',{status}));vi.stubGlobal('fetch',request);
    const ai=intelligence(dir(),'fixture',productionGeminiOptions(enabled),'fake');
    for(let i=0;i<2;i++){const r=dailySyntheticCase();expect((await ai.review(r)).variants).toEqual([]);expect(r.narrativeSource).toBe('template');}
    expect(request).toHaveBeenCalledTimes(1);
  });
  it('keeps the local report if only one request remains and the primary fails',async()=>{
    const request=vi.fn(async()=>new Response('{}',{status:503}));vi.stubGlobal('fetch',request);
    const ai=intelligence(dir(5),'fixture',productionGeminiOptions(enabled),'fake');const r=dailySyntheticCase();
    expect((await ai.review(r)).variants).toEqual([]);expect(r.narrativeSource).toBe('template');
    expect(ai.meter().calls).toBe(6);expect(request).toHaveBeenCalledTimes(1);
  });
  it('tries the backup on invalid model output, but preserves the template if both fail',async()=>{
    const request=vi.fn(async()=>({ok:true,json:async()=>({output_text:'{"summary":"100%","actions":[]}'})}));vi.stubGlobal('fetch',request);
    const ai=intelligence(dir(),'fixture',productionGeminiOptions(enabled),'fake');const r=dailySyntheticCase();const original=r.summary;
    expect((await ai.review(r)).variants).toEqual([]);expect(r.summary).toBe(original);expect(r.narrativeSource).toBe('template');
    expect(ai.count()).toBe(2);expect(request).toHaveBeenCalledTimes(2);
  });
  it('stops the runner on a common transport failure',async()=>{
    const request=vi.fn(async()=>{throw new TypeError('fictional transport error',{cause:{code:'ENOTFOUND'}});});vi.stubGlobal('fetch',request);
    const ai=intelligence(dir(),'fixture',productionGeminiOptions(enabled),'fake');
    await ai.review(dailySyntheticCase());await ai.review(dailySyntheticCase());
    expect(request).toHaveBeenCalledTimes(1);
  });
  it('keeps ordinary partial or provisional reports entirely local',async()=>{
    const request=vi.fn();vi.stubGlobal('fetch',request);
    const ai=intelligence(dir(),'fixture',productionGeminiOptions(enabled),'fake');
    for(const r of [{...dailySyntheticCase(),coverage:'partial' as const},{...dailySyntheticCase(),phase:'provisional' as const}])expect((await ai.review(r)).variants).toEqual([]);
    expect(request).not.toHaveBeenCalled();expect(ai.count()).toBe(0);
  });
});
