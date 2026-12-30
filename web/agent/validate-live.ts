import { existsSync, readFileSync, writeFileSync, renameSync } from 'node:fs';
import { resolve } from 'node:path';
import { intelligence } from './intelligence.ts';
import { geminiPreflight } from './gemini-diagnostics.ts';
import type { Report } from '../src/assistant/engine.ts';

// A controlled case: the same input for each model. Never read or upload habit data.
function fixture(): Report {
  return { id: 'synthetic-test', cadence: 'weekly', phase: 'provisional', coverage: 'partial',
    periodStart: '2026-01-05', periodEnd: '2026-01-11', decisionCutoff: '2026-01-08',
    rulesVersion: 'test-only', evidence: [], metrics: { tasks: { planned: 8, completed: 4,
      missed: 2, unplanned: 0, unknown: 2 }, focusSeconds: 7200, journalEntries: 0,
      writingDays: 0, money: {} }, summary: '', actions: [], narrativeSource: 'template', proposalIds: [] };
}
const allowed = ['gemini-3.5-flash-lite', 'gemini-helium', 'gemini-3.8-flash', 'gemini-4-hydrogen', 'gemini-3.1-flash-lite'];
export async function validateLive(dir: string, config: { model?: string; advancedModel?: string; dailyLimit?: number }, key: string | undefined, firebase: object, allowRetryFive = false) {
  const models = [...new Set([config.model, config.advancedModel, ...allowed])].filter((m): m is string => !!m && allowed.includes(m)).slice(0, 5);
  const preflight = await geminiPreflight(key);
  console.log(`Gemini autenticación/red: ${preflight.status} (${preflight.ms} ms)`);
  // Retry permission affects only this explicit synthetic validation, never the saved configuration.
  const normalCap = Number.isInteger(config.dailyLimit) ? Math.min(120, Math.max(0, config.dailyLimit!)) : 6;
  const validationCap = allowRetryFive && normalCap > 0 ? Math.max(normalCap,10) : normalCap;
  console.log(`Límite regular: ${normalCap}; límite de esta validación: ${validationCap}; reintento: ${allowRetryFive?'autorizado':'no'}`);
  const prior = preflight.status === 'ok' ? intelligence(dir,'synthetic-test',{dailyLimit:validationCap},key).meter().models : {};
  // A limited retry should spend the available calls on models without a valid response today.
  if (allowRetryFive) models.sort((a,b)=>Number((prior[a]?.valid??0)>0)-Number((prior[b]?.valid??0)>0)
    || (prior[a]?.calls??0)-(prior[b]?.calls??0));
  const results = [];
  let stopReason: string | undefined;
  for (const model of models) {
    if(preflight.status !== 'ok') {
      results.push({model,attempted:false,valid:false,status:'preflight:'+preflight.status,ms:0,inputTokens:0,outputTokens:0,sample:null});
      console.log(`${model}: omitido (preflight ${preflight.status})`);
      continue;
    }
    const previouslyValidatedToday = (prior[model]?.valid??0)>0;
    if ((allowRetryFive && previouslyValidatedToday) || stopReason) {
      const status = previouslyValidatedToday ? 'previously-validated-today' : 'skipped-after:'+stopReason;
      results.push({model,attempted:false,valid:false,previouslyValidatedToday,status,ms:0,inputTokens:0,outputTokens:0,sample:null});
      console.log(`${model}: ${status} (0 ms)`);
      continue;
    }
    const ai = intelligence(dir, 'synthetic-test', { model, advancedModel: model,
      dailyLimit: validationCap, compare: false, memory: false, analyst: false, syntheticValidation: true }, key);
    const before = { ...ai.meter().models[model] };
    const start = Date.now();
    const { variants } = await ai.review(fixture());
    const after = ai.meter().models[model];
    const sample = variants[0];
    const attempted = ai.count() > 0;
    const result = { model, attempted, valid: !!sample, previouslyValidatedToday, status: !key ? 'missing-key' : attempted ? after?.last : previouslyValidatedToday ? 'previously-validated-today' : before.last === 'network:timeout' ? 'previously-timed-out-today' : 'quota-or-disabled',
      ms: attempted ? Date.now() - start : 0, inputTokens: (after?.input ?? 0) - (before.input ?? 0),
      outputTokens: (after?.output ?? 0) - (before.output ?? 0), sample: sample ? { summary: sample.summary, actions: sample.actions } : null };
    results.push(result);
    console.log(`${model}: ${result.status} (${result.ms} ms)`);
    // A single slow model does not establish a general network failure. Continue
    // with other models, but never retry that request automatically.
    if (result.status?.startsWith('HTTP 401') || result.status?.startsWith('HTTP 403') ||
        (result.status?.startsWith('network:') && result.status !== 'network:timeout')) stopReason = result.status;
  }
  const result = { date: new Date().toISOString(), firebase, syntheticOnly: true, preflight, normalCap, validationCap, models: results };
  const output = resolve(dir, 'live-validation.json');
  writeFileSync(output + '.new', JSON.stringify(result, null, 2), { mode: 0o600 });
  renameSync(output + '.new', output);
  // Retain synthetic comparison results even if a later run is only a quota/authentication check.
  if (results.some(m=>m.attempted)) {
    const historyPath=resolve(dir,'live-validation-history.json');
    let history:unknown[]=[];
    if(existsSync(historyPath)) { try { const old=JSON.parse(readFileSync(historyPath,'utf8')); if(Array.isArray(old)) history=old; } catch { /* latest receipt remains usable */ } }
    writeFileSync(historyPath+'.new',JSON.stringify([...history,result].slice(-12),null,2),{mode:0o600});
    renameSync(historyPath+'.new',historyPath);
  }
  return result;
}
