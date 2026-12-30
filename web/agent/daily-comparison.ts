import { existsSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { createHash } from 'node:crypto';
import { intelligence, quotaDay, VALIDATED_LITE_MODELS } from './intelligence.ts';
import { geminiPreflight } from './gemini-diagnostics.ts';
import type { Report } from '../src/assistant/engine.ts';

export const DAILY_MODELS = VALIDATED_LITE_MODELS;
const MAX_GENERATIONS = 2;
type Config = { dailyLimit?: number };

// Read the existing meter without creating, resetting, or consuming anything.
export function comparisonBudget(dir: string, config: Config, now = new Date()) {
  return budgetFor(dir, config, DAILY_MODELS, now);
}

export function primaryDailyBudget(dir: string, config: Config, now = new Date()) {
  return budgetFor(dir, config, [DAILY_MODELS[0]], now);
}

function budgetFor(dir: string, config: Config, models: readonly string[], now: Date) {
  const day = quotaDay(now);
  const maxGenerations = models.length;
  const cap = Number.isInteger(config.dailyLimit) && config.dailyLimit! >= 0 && config.dailyLimit! <= 120 ? config.dailyLimit! : null;
  const closed = (reason: string) => ({ day, cap, used: null, remaining: 0, ready: false, reason, maxGenerations });
  if (cap === null) return closed('invalid-configured-limit');
  const meter = resolve(dir, 'meter.json');
  if (!existsSync(meter)) return closed('missing-meter');
  try {
    const value = JSON.parse(readFileSync(meter, 'utf8'));
    const natural = (v: unknown) => typeof v === 'number' && Number.isSafeInteger(v) && v >= 0;
    if (typeof value.day !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value.day) || !Number.isFinite(Date.parse(value.day + 'T00:00Z')) || new Date(value.day + 'T00:00Z').toISOString().slice(0,10) !== value.day || value.day > day || !natural(value.calls) || !value.models || typeof value.models !== 'object' || Array.isArray(value.models)) return closed('invalid-meter');
    const counters = Object.values(value.models) as Record<string, unknown>[];
    if (counters.some(m => !m || !['calls','valid','input','output','ms','limited'].every(k => natural(m[k]))) || counters.reduce((sum, m) => sum + Number(m.calls), 0) !== value.calls || (value.history !== undefined && !Array.isArray(value.history))) return closed('invalid-meter');
    const used = value.day === day ? Number(value.calls) : 0;
    const remaining = Math.max(0, cap - used);
    const modelLimited = value.day === day && models.some(model => (value.models[model]?.limited ?? 0) > 0 || (value.models[model]?.calls ?? 0) >= 60);
    const ready = remaining >= maxGenerations && !modelLimited;
    return { day, cap, used, remaining, ready, reason: ready ? 'available-local-budget' : modelLimited ? 'model-limited' : 'insufficient-local-budget', maxGenerations };
  } catch { return closed('invalid-meter'); }
}

// Fixed fictional case. Neither the caller nor the configuration can supply a
// real report, prompt, owner, Firebase dataset, journal entry, or task title.
export function dailySyntheticCase(): Report {
  return {
    id: 'synthetic-daily-v1', cadence: 'daily', periodStart: '2026-01-05', periodEnd: '2026-01-05', decisionCutoff: '2026-01-05',
    phase: 'final', coverage: 'complete', rulesVersion: 'synthetic-only', narrativeSource: 'template', proposalIds: [],
    metrics: { tasks: { planned: 5, completed: 3, missed: 2, unknown: 0, unplanned: 0 }, money: {}, focusSeconds: 5400, journalEntries: 0, writingDays: 0 },
    evidence: [
      { habitId: 'fake-a', alias: 'Ficha ficticia A', fromMinutes: 20, completed: 1, eligible: 1, unknown: 0, revision: 1, rate: 1 },
      { habitId: 'fake-b', alias: 'Ficha ficticia B', fromMinutes: 20, completed: 0, eligible: 1, unknown: 0, revision: 1, rate: 0 },
    ],
    summary: 'Caso ficticio local.', actions: ['Revisar prioridades.'],
  };
}

export async function compareDailySynthetic(dir: string, config: Config, key: string | undefined) {
  const budget = comparisonBudget(dir, config);
  // Do not even contact the provider's authentication endpoint when the local
  // budget is exhausted. Keep the previously published report untouched.
  if (!budget.ready || budget.used === null || budget.cap === null) return { status: 'blocked', budget, modelCalls: 0, syntheticOnly: true, models: [] };
  const preflight = await geminiPreflight(key);
  if (preflight.status !== 'ok') return { status: 'preflight-failed', budget, preflight, modelCalls: 0, syntheticOnly: true, models: [] };
  const maxCap = Math.min(budget.cap, budget.used + MAX_GENERATIONS);
  const models = [];
  let modelCalls = 0;
  for (const model of DAILY_MODELS) {
    // Do not cross a quota-day boundary or silently retry a failed generation.
    if (quotaDay() !== budget.day) break;
    const ai = intelligence(dir, 'synthetic-daily-v1', { model, advancedModel: model, compare: false, memory: false, analyst: false, dailyLimit: maxCap, syntheticValidation: true }, key);
    const previous = { ...ai.meter().models[model] };
    const start = Date.now();
    const result = await ai.review(dailySyntheticCase());
    const counter = ai.meter().models[model];
    const attempted = ai.count() === 1;
    modelCalls += ai.count();
    const variant = result.variants[0];
    const status = attempted ? counter?.last ?? 'unknown' : 'skipped-by-local-guard';
    models.push({ model, attempted, valid: !!variant, status, ms: attempted ? Date.now() - start : 0,
      inputTokens: attempted ? (counter?.input ?? 0) - (previous?.input ?? 0) : 0,
      outputTokens: attempted ? (counter?.output ?? 0) - (previous?.output ?? 0) : 0,
      sample: variant ? { summary: variant.summary, actions: variant.actions } : null });
    if (!attempted || /^HTTP (401|403|429)\b/.test(status) || (status.startsWith('network:') && status !== 'network:timeout')) break;
  }
  const result = { date: new Date().toISOString(), status: models.length === 2 && models.every(m => m.valid) ? 'both-valid' : 'incomplete', budget, preflight, modelCalls, syntheticOnly: true, models };
  if (modelCalls) {
    const path = resolve(dir, 'daily-comparison.json');
    writeFileSync(path + '.new', JSON.stringify(result, null, 2), { mode: 0o600 });
    renameSync(path + '.new', path);
  }
  return result;
}

const RETRY_MODEL = DAILY_MODELS[1];

// Only a same-day, exact two-model comparison with a successful primary and a
// timed-out fallback qualifies. Preserve the original receipt, and allow at
// most one retry reservation for that receipt, even after an interruption.
export function dailyRetryBudget(dir: string, config: Config, now = new Date()) {
  const budget = budgetFor(dir, config, [RETRY_MODEL], now);
  const closed = (reason: string) => ({ ...budget, ready: false, reason, model: RETRY_MODEL, originalHash: null as string | null });
  if (!budget.ready) return closed(budget.reason);
  try {
    const raw = readFileSync(resolve(dir, 'daily-comparison.json'), 'utf8');
    const r = JSON.parse(raw);
    const date = new Date(r.date);
    const [primary, fallback] = Array.isArray(r.models) ? r.models : [];
    if (!Number.isFinite(date.getTime()) || date > now || quotaDay(date) !== budget.day || r.syntheticOnly !== true || r.status !== 'incomplete' || r.modelCalls !== 2 || r.models?.length !== 2 || r.preflight?.status !== 'ok' || primary?.model !== DAILY_MODELS[0] || primary?.attempted !== true || primary?.valid !== true || primary?.status !== 'ok' || fallback?.model !== RETRY_MODEL || fallback?.attempted !== true || fallback?.valid !== false || fallback?.status !== 'network:timeout') return closed('no-eligible-same-day-timeout');
    const originalHash = createHash('sha256').update(raw).digest('hex');
    if (existsSync(resolve(dir, `daily-comparison-retry-${originalHash}.json`))) return closed('retry-already-reserved');
    return { ...budget, model: RETRY_MODEL, originalHash };
  } catch { return closed('missing-or-invalid-comparison'); }
}

export async function retryDailyFallback(dir: string, config: Config, key: string | undefined) {
  const budget = dailyRetryBudget(dir, config);
  if (!budget.ready || budget.cap === null || budget.used === null || !budget.originalHash) return { status: 'blocked', budget, modelCalls: 0, syntheticOnly: true, models: [] };
  const receiptPath = resolve(dir, `daily-comparison-retry-${budget.originalHash}.json`);
  const started = { date: new Date().toISOString(), syntheticOnly: true, status: 'reserved', originalHash: budget.originalHash, retryModel: RETRY_MODEL };
  writeFileSync(receiptPath, JSON.stringify(started), { flag: 'wx', mode: 0o600 });
  const preflight = await geminiPreflight(key);
  const models = [];
  let modelCalls = 0;
  let status = preflight.status !== 'ok' ? 'preflight-failed' : 'day-changed';
  if (preflight.status === 'ok' && quotaDay() === budget.day) {
    const ai = intelligence(dir, 'synthetic-daily-v1', { model: RETRY_MODEL, advancedModel: RETRY_MODEL, compare: false, memory: false, analyst: false, dailyLimit: Math.min(budget.cap, budget.used + 1) }, key);
    const previous = { ...ai.meter().models[RETRY_MODEL] };
    const start = Date.now();
    // Deliberately use the ordinary daily 35-second timeout rather than the
    // extended validation timeout. The fictional prompt is unchanged.
    const r = await ai.review(dailySyntheticCase());
    const counter = ai.meter().models[RETRY_MODEL];
    modelCalls = ai.count();
    const variant = r.variants[0];
    models.push({ model: RETRY_MODEL, attempted: modelCalls === 1, valid: !!variant, status: modelCalls ? counter?.last ?? 'unknown' : 'skipped-by-local-guard',
      ms: modelCalls ? Date.now() - start : 0, inputTokens: modelCalls ? (counter?.input ?? 0) - (previous?.input ?? 0) : 0,
      outputTokens: modelCalls ? (counter?.output ?? 0) - (previous?.output ?? 0) : 0,
      sample: variant ? { summary: variant.summary, actions: variant.actions } : null });
    status = variant ? 'both-valid-after-retry' : 'retry-incomplete';
  }
  const result = { ...started, status, budget, preflight, modelCalls, timeoutMs: 35000, models };
  writeFileSync(receiptPath + '.new', JSON.stringify(result, null, 2), { mode: 0o600 });
  renameSync(receiptPath + '.new', receiptPath);
  return result;
}
