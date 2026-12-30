import { speechResponse } from './tts-test-fixture';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { quotaDay,intelligence,productionGeminiOptions } from '../../agent/intelligence';
import { specialistBudget,validateSpecialist,specialistPreview } from '../../agent/specialist-validation';
import { readMeterSnapshot } from '../../agent/meter-sync';
import { specialistCase,SPECIALIST_MODELS,type SpecialistModel } from '../../agent/specialist-contracts';
const paths:string[]=[];
const key='fictional-specialist-key-123456';
function dir(calls=5){const d=mkdtempSync(join(tmpdir(),'tm-specialist-'));paths.push(d);writeFileSync(join(d,'meter.json'),JSON.stringify({day:quotaDay(),calls,models:{'gemini-3.5-flash-lite':{calls,valid:calls,input:0,output:0,ms:0,limited:0,last:'ok'}},history:[]}));return d;}
const config={dailyLimit:6};
function response(x:unknown){return new Response(JSON.stringify(x),{status:200});}
afterEach(()=>{vi.unstubAllGlobals();for(const d of paths.splice(0))rmSync(d,{recursive:true,force:true});});

describe('specialist model diagnostics',()=>{
  it.each(Object.keys(SPECIALIST_MODELS) as SpecialistModel[])('uses a precise endpoint, one request and the shared meter for %s',async model=>{
    const d=dir();const role=SPECIALIST_MODELS[model];const output=role==='speech'?speechResponse():role==='classification'?{answers:{priority:{type:'choice',choice:'urgent',confidence:.95}}}:role==='aggregation'?{output_text:'{"tasksRemaining":2,"habitsRemaining":2,"priorities":["tasks","habits","focus"]}'}:role==='embedding'?{embedding:{values:Array(768).fill(.1)}}:{output_text:'{"selected":["C","B"],"minutes":45}'};
    const request=vi.fn(async(_url:string,init:RequestInit)=>init.method==='GET'?response({name:'models/'+model,supportedGenerationMethods:['generateContent','embedContent']}):response({...output,usage:{total_input_tokens:20,total_output_tokens:role==='classification'?0:8}}));vi.stubGlobal('fetch',request);
    expect(await validateSpecialist(d,config,model,key)).toMatchObject({model,valid:true,modelCalls:1,status:'validated',firebaseReads:0,firebaseWrites:0,inputTokens:20});
    expect(request).toHaveBeenCalledTimes(2);expect(request.mock.calls[1][0]).toBe('https://generativelanguage.googleapis.com/v1beta/'+specialistCase(model).endpoint);
    expect(readMeterSnapshot(d,6).calls).toBe(6);expect(readMeterSnapshot(d,6).models[model].valid).toBe(1);
    expect(specialistBudget(d,config,model).reason).toBe('already-reserved');
    expect(readFileSync(join(d,`specialist-${quotaDay()}-${model}.json`),'utf8')).not.toContain(key);
    expect(await validateSpecialist(d,config,model,key)).toMatchObject({modelCalls:0,status:'blocked'});expect(request).toHaveBeenCalledTimes(2);
  });
  it('does not contact provider when quota is closed, model is unrecognized or key malformed',async()=>{
    const request=vi.fn();vi.stubGlobal('fetch',request);
    expect((await validateSpecialist(dir(6),config,'gemini-decision-2',key)).modelCalls).toBe(0);
    expect((await validateSpecialist(dir(),config,'../../unknown',key)).modelCalls).toBe(0);
    expect((await validateSpecialist(dir(),config,'gemini-decision-2','bad')).modelCalls).toBe(0);
    expect(request).not.toHaveBeenCalled();
  });
  it('blocks unverified metadata without consuming the generation budget',async()=>{
    const d=dir();const request=vi.fn(async()=>response({name:'models/different',supportedGenerationMethods:['generateContent']}));vi.stubGlobal('fetch',request);
    expect(await validateSpecialist(d,config,'gemma-4-31b-it',key)).toMatchObject({modelCalls:0,status:'metadata-blocked'});
    expect(readMeterSnapshot(d,6).calls).toBe(5);expect(request).toHaveBeenCalledTimes(1);
  });
  it('counts wrong synthetic answers without retrying',async()=>{
    const d=dir();const request=vi.fn(async(_url:string,init:RequestInit)=>init.method==='GET'?response({name:'models/gemini-decision-2'}):response({answers:{priority:{type:'choice',choice:'completed',confidence:.98}}}));vi.stubGlobal('fetch',request);
    expect(await validateSpecialist(d,config,'gemini-decision-2',key)).toMatchObject({modelCalls:1,valid:false,status:'failed',providerStatus:'invalid'});
    expect(request).toHaveBeenCalledTimes(2);expect(readMeterSnapshot(d,6).calls).toBe(6);
  });
  it('allows exactly one explicitly requested 503 retry and preserves both attempts',async()=>{
    const d=dir(),config={dailyLimit:30};let generations=0;
    const request=vi.fn(async(_url:string,init:RequestInit)=>init.method==='GET'?response({name:'models/gemma-4-26b-a4b-it',supportedGenerationMethods:['generateContent']}):++generations===1?new Response('{}',{status:503}):response({output_text:'{"tasksRemaining":2,"habitsRemaining":2,"priorities":["tasks","habits","focus"]}'}));vi.stubGlobal('fetch',request);
    expect(await validateSpecialist(d,config,'gemma-4-26b-a4b-it',key)).toMatchObject({status:'failed',modelCalls:1});
    expect(specialistBudget(d,config,'gemma-4-26b-a4b-it').reason).toBe('already-reserved');
    expect(await validateSpecialist(d,config,'gemma-4-26b-a4b-it',key,true)).toMatchObject({status:'validated',modelCalls:1,retry:true});
    expect(await validateSpecialist(d,config,'gemma-4-26b-a4b-it',key,true)).toMatchObject({status:'blocked',modelCalls:0});
    expect(readMeterSnapshot(d,30).calls).toBe(7);expect(request).toHaveBeenCalledTimes(4);
  });
  it('preview is local-only and production mode cannot invoke diagnostic models',async()=>{
    const d=dir(),raw=readFileSync(join(d,'meter.json'),'utf8');const request=vi.fn();vi.stubGlobal('fetch',request);
    expect(specialistPreview(d,config).models).toHaveLength(Object.keys(SPECIALIST_MODELS).length);expect(readFileSync(join(d,'meter.json'),'utf8')).toBe(raw);
    const ai=intelligence(d,'fixture',productionGeminiOptions({dailyLimit:6,allowGeminiReports:true}),key);expect(await ai.probeSpecialist('gemini-decision-2')).toBe(false);expect(request).not.toHaveBeenCalled();
  });
});
