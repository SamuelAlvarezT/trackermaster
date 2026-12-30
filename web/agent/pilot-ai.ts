import { existsSync, renameSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { intelligence, safeContext, productionGeminiOptions, quotaDay, eligibleRoutedPartialPilot } from './intelligence.ts';
import { DAILY_MODELS, primaryDailyBudget, comparisonBudget } from './daily-comparison.ts';
import { plausibleGeminiKey } from './gemini-diagnostics.ts';
import type { Report } from '../src/assistant/engine.ts';
import { eligiblePartialPilot } from './pilot-create.ts';

type Config = { dailyLimit?: number };
const model = DAILY_MODELS[0];
function receiptPath(dir: string, day: string) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(day) || !Number.isFinite(Date.parse(day + 'T00:00Z')) || new Date(day + 'T00:00Z').toISOString().slice(0,10) !== day) throw Error('PILOT_DAY_NOT_AVAILABLE');
  return resolve(dir, `ai-pilot-${day}.json`);
}
export function aiPilotBudget(dir: string, config: Config, day: string) {
  const path = receiptPath(dir, day);
  const budget = primaryDailyBudget(dir, config);
  const reserved = existsSync(path);
  return { ...budget, ready: budget.ready && !reserved, reason: reserved ? 'pilot-ai-already-reserved' : budget.reason, model };
}

export function routedPilotBudget(dir: string, config: Config, day: string) {
  const path=receiptPath(dir,day);
  const policy=productionGeminiOptions(config);
  const budget=comparisonBudget(dir,{dailyLimit:policy.dailyLimit});
  const reserved=existsSync(path);
  return {...budget,ready:budget.ready&&!reserved,reason:reserved?'pilot-ai-already-reserved':budget.reason,models:DAILY_MODELS};
}

// Manual, separately authorized pilot. Uses the same receipt as the legacy
// pilot, so neither path can make additional requests for an interrupted day.
export async function reviewRoutedPilot(dir:string,config:Config,key:string|undefined,day:string,report:Report,partialOnly=false) {
  if(report.cadence!=='daily'||report.phase!=='final'||(partialOnly?!eligibleRoutedPartialPilot(report):report.coverage!=='complete')||report.periodStart!==day||report.periodEnd!==day||report.proposalIds.length||report.narrativeSource!=='template') throw Error('PILOT_AI_PARTIAL');
  safeContext(report);
  const budget=routedPilotBudget(dir,config,day);
  if(!budget.ready||budget.used===null||budget.cap===null||quotaDay()!==budget.day) throw Error('PILOT_AI_NOT_READY');
  if(!plausibleGeminiKey(key)) throw Error('PILOT_AI_INVALID_KEY');
  const path=receiptPath(dir,day);
  const started={date:day,time:new Date().toISOString(),models:DAILY_MODELS,source:'aggregate-only',coverage:report.coverage,status:'reserved'};
  writeFileSync(path,JSON.stringify(started),{flag:'wx',mode:0o600});
  const ai=intelligence(dir,'personal-routed-pilot', {...productionGeminiOptions({dailyLimit:Math.min(budget.cap,budget.used+2),allowGeminiReports:true}), quotaDayGuard:budget.day,allowDec25PartialPilot:partialOnly},key);
  const analysis=await ai.review(report);
  const modelCalls=ai.count();
  const event={...started,status:analysis.variants.length?'validated':'local-fallback',modelCalls,selectedModel:analysis.variants[0]?.model??null};
  writeFileSync(path+'.new',JSON.stringify(event),{mode:0o600});
  renameSync(path+'.new',path);
  return {modelCalls,analysis};
}

// Called only after fresh source data and owner authorization (complete by
// default; the explicitly selected partial pilot has a narrow evidence gate).
// Reserve once before contacting Google; do not retry after interruption.
export async function reviewPrimaryPilot(dir: string, config: Config, key: string | undefined, day: string, report: Report, partialOnly = false) {
  if (report.cadence !== 'daily' || report.phase !== 'final' || (partialOnly ? !eligiblePartialPilot(report) : report.coverage !== 'complete') || report.periodStart !== day || report.periodEnd !== day || report.proposalIds.length || report.narrativeSource !== 'template') throw Error('PILOT_AI_PARTIAL');
  safeContext(report); // strict runtime allowlist before any request
  const budget = aiPilotBudget(dir, config, day);
  if (!budget.ready || budget.used === null || budget.cap === null) throw Error('PILOT_AI_NOT_READY');
  if (!plausibleGeminiKey(key)) throw Error('PILOT_AI_INVALID_KEY');
  const path = receiptPath(dir, day);
  const started = { date: day, time: new Date().toISOString(), model, source: 'aggregate-only', coverage: report.coverage, status: 'reserved' };
  writeFileSync(path, JSON.stringify(started), { flag: 'wx', mode: 0o600 });
  // No fallback, no comparisons, no embeddings, no analyst, no auth preflight.
  const ai = intelligence(dir, 'personal-pilot-single', { model, advancedModel: model, dailyLimit: Math.min(budget.cap, budget.used + 1), compare: false, memory: false, analyst: false }, key);
  const analysis = await ai.review(report);
  const modelCalls = ai.count();
  const status = analysis.variants.length ? 'validated' : 'local-fallback';
  const event = { ...started, status, modelCalls, providerStatus: ai.meter().models[model]?.last ?? 'not-attempted' };
  writeFileSync(path + '.new', JSON.stringify(event), { mode: 0o600 });
  renameSync(path + '.new', path);
  return { modelCalls, analysis };
}
