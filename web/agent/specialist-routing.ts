import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { SPECIALIST_MODELS, type SpecialistModel } from './specialist-contracts.ts';
import { GEMMA_CONTRACT } from './gemma-review.ts';

const roles = {
  daily: ['gemma-4-26b-a4b-it','gemma-4-31b-it','gemini-3.6-flash'],
  weekly: ['gemini-3.8-flash','gemini-helium','gemini-3.6-flash'],
  monthly: ['gemini-4-hydrogen','gemini-helium','gemini-3.8-flash','gemini-3.6-flash'],
} as const;
export const ROUTE_MODELS = [...new Set(Object.values(roles).flat())];
export function validatedSpecialists(dir:string,day:string):SpecialistModel[] {
  if(!existsSync(dir))return [];
  const cutoff=Date.parse(day+'T00:00Z')-30*86400000;
  const ok=new Set<SpecialistModel>();
  for(const file of readdirSync(dir)) {
    const match=/^specialist-(\d{4}-\d{2}-\d{2})-([a-z0-9.-]+)\.json$/.exec(file);
    if(!match)continue;
    const [,receiptDay,rawModel]=match;
    const model=rawModel.endsWith('-retry')?rawModel.slice(0,-6):rawModel;
    if(!Object.hasOwn(SPECIALIST_MODELS,model)||receiptDay>day||!(Date.parse(receiptDay+'T00:00Z')>=cutoff))continue;
    try {
      const x=JSON.parse(readFileSync(resolve(dir,file),'utf8'));
      if(x.model===model&&x.role===SPECIALIST_MODELS[model as SpecialistModel]&&(x.role!=='aggregation'||x.contract===GEMMA_CONTRACT)&&x.quotaDay===receiptDay&&x.syntheticOnly===true&&x.modelCalls===1&&x.valid===true&&x.status==='validated'&&x.providerStatus==='ok')ok.add(model as SpecialistModel);
    } catch { /* corrupt or incomplete receipts never authorize a model */ }
  }
  return [...ok];
}

export function reportRoute(cadence:'daily'|'weekly'|'monthly',validated:readonly string[],enabled:boolean) {
  const lite=['gemini-3.5-flash-lite','gemini-3.1-flash-lite'];
  if(!enabled)return lite;
  const primary=roles[cadence].find(model=>validated.includes(model));
  // Use the independently validated Flash alternative for advanced reports;
  // retain the known reliable Lite backup for daily or when only one specialist passed.
  const backup=cadence!=='daily'&&primary!=='gemini-3.6-flash'&&validated.includes('gemini-3.6-flash')?'gemini-3.6-flash':lite[0];
  return primary?[primary,backup]:lite;
}

export function specialistRoutePreview(dir:string,day:string,enabled:boolean) {
  const validated=validatedSpecialists(dir,day);
  return {enabled,validated,unvalidated:ROUTE_MODELS.filter(m=>!validated.includes(m)),routes:{
    daily:reportRoute('daily',validated,enabled),weekly:reportRoute('weekly',validated,enabled),monthly:reportRoute('monthly',validated,enabled)
  }};
}
