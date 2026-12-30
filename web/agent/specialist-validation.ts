import { existsSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { intelligence, quotaDay, productionGeminiOptions } from './intelligence.ts';
import { plausibleGeminiKey, networkStatus, safeHttpStatus } from './gemini-diagnostics.ts';
import { sanitizeMeter } from './meter-sync.ts';
import { isSpecialistModel, SPECIALIST_MODELS, type SpecialistModel } from './specialist-contracts.ts';
import { GEMMA_CONTRACT } from './gemma-review.ts';

const receipt=(dir:string,day:string,model:SpecialistModel,retry=false)=>resolve(dir,`specialist-${day}-${model}${retry?'-retry':''}.json`);
type Config={dailyLimit?:unknown};
export function specialistBudget(dir:string,config:Config,model:unknown,now=new Date(),retry=false) {
  const day=quotaDay(now),cap=productionGeminiOptions(config).dailyLimit??0;
  const closed=(reason:string)=>({day,cap,used:null as number|null,remaining:0,ready:false,reason});
  if(!isSpecialistModel(model))return closed('unknown-model');
  try {
    const m=sanitizeMeter(JSON.parse(readFileSync(resolve(dir,'meter.json'),'utf8')),cap);
    if(m.day>day)return closed('meter-future-day');
    const used=m.day===day?m.calls:0,remaining=Math.max(0,cap-used);
    let retryAllowed=false;
    if(retry)try {const x=JSON.parse(readFileSync(receipt(dir,day,model),'utf8'));retryAllowed=x.model===model&&x.quotaDay===day&&x.syntheticOnly===true&&x.modelCalls===1&&x.status==='failed'&&x.valid===false&&typeof x.providerStatus==='string'&&/^HTTP 503\b/.test(x.providerStatus);}catch{/* fail closed */}
    const reason=existsSync(receipt(dir,day,model,retry))?'already-reserved':retry&&!retryAllowed?'not-retryable':m.day===day&&(m.models[model]?.limited??0)>0?'model-limited':remaining<1?'budget-exhausted':'available';
    return {day,cap,used,remaining,ready:reason==='available',reason};
  }catch{return closed('meter-invalid-or-missing');}
}
export function specialistPreview(dir:string,config:Config) {
  return {models:Object.keys(SPECIALIST_MODELS).map(model=>({model,role:SPECIALIST_MODELS[model as SpecialistModel],...specialistBudget(dir,config,model)})),syntheticOnly:true,modelCalls:0,firebaseReads:0,firebaseWrites:0};
}

// Confirm the precise model resource using metadata only. Availability is not
// evidence of Free Tier: the operator checks billing before the command.
async function modelMetadata(model:SpecialistModel,key:string) {
  try {
    const res=await fetch('https://generativelanguage.googleapis.com/v1beta/models/'+model,{method:'GET',redirect:'error',headers:{'x-goog-api-key':key},signal:AbortSignal.timeout(15000)});
    if(!res.ok)return safeHttpStatus(res);
    const x=await res.json() as {name?:unknown;supportedGenerationMethods?:unknown};
    if(x.name!=='models/'+model)return 'metadata-mismatch';
    const method=SPECIALIST_MODELS[model]==='embedding'?'embedContent':SPECIALIST_MODELS[model]==='aggregation'||model==='gemini-3.8-flash'||model==='gemini-3.6-flash'?'generateContent':null;
    if(method&&(!Array.isArray(x.supportedGenerationMethods)||!x.supportedGenerationMethods.includes(method)))return 'method-not-listed';
    return 'ok';
  }catch(e){return networkStatus(e);}
}
export async function validateSpecialist(dir:string,config:Config,model:unknown,key:unknown,retry=false) {
  const budget=specialistBudget(dir,config,model,new Date(),retry);
  const base={syntheticOnly:true,firebaseReads:0,firebaseWrites:0};
  if(!isSpecialistModel(model)||!budget.ready||budget.used===null||!plausibleGeminiKey(key))return {...base,modelCalls:0,status:'blocked',reason:budget.ready?'invalid-key':budget.reason};
  const preflight=await modelMetadata(model,key);
  if(preflight!=='ok'||quotaDay()!==budget.day)return {...base,model,modelCalls:0,status:'metadata-blocked',preflight};
  const file=receipt(dir,budget.day,model,retry);
  const initial={model,role:SPECIALIST_MODELS[model],...(SPECIALIST_MODELS[model]==='aggregation'?{contract:GEMMA_CONTRACT}:{}),quotaDay:budget.day,syntheticOnly:true,status:'reserved',time:new Date().toISOString(),retry};
  writeFileSync(file,JSON.stringify(initial),{flag:'wx',mode:0o600});
  const ai=intelligence(dir,'specialist-synthetic-only',{dailyLimit:Math.min(budget.cap,budget.used+1),syntheticValidation:true,quotaDayGuard:budget.day},key);
  const before={...ai.meter().models[model]};
  const valid=await ai.probeSpecialist(model),after=ai.meter().models[model],modelCalls=ai.count();
  const result={...initial,...base,modelCalls,valid,status:modelCalls===1?(valid?'validated':'failed'):'blocked',providerStatus:modelCalls===1?after?.last??'unknown':'not-attempted',inputTokens:modelCalls?(after?.input??0)-(before.input??0):0,outputTokens:modelCalls?(after?.output??0)-(before.output??0):0,ms:modelCalls?(after?.ms??0)-(before.ms??0):0};
  writeFileSync(file+'.new',JSON.stringify(result),{mode:0o600});renameSync(file+'.new',file);
  return result;
}
