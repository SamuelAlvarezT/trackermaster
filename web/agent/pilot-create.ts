import { createHash } from 'node:crypto';
import { isDeepStrictEqual } from 'node:util';
import { collection, doc, getDocFromServer, getDocsFromServer, limit, query, runTransaction, serverTimestamp, Timestamp, where, type Firestore, type DocumentSnapshot, type QueryConstraint } from 'firebase/firestore';
import { addDays, buildReport, compareReport, dayNumber, tasksForPeriod, type Policy, type RecordRow, type Report } from '../src/assistant/engine.ts';
import { assertPilotDay } from './pilot.ts';
import { eligibleRoutedPartialPilot } from './intelligence.ts';

type Source = { dataset: unknown; completedAt: unknown; token: unknown };
export type PilotData = Pick<Parameters<typeof buildReport>[0], 'habits' | 'accounts' | 'tasks' | 'logs' | 'sessions' | 'transactions' | 'journal' | 'policies'>;
type Payload = Report & { inputHash: string; sourceCompletedAt: number };
type PilotStore = {
  exists(day: string): Promise<boolean>;
  load(day: string): Promise<PilotData>;
  prior(day: string): Promise<Report | undefined>;
  revalidate?(day: string): Promise<void>;
  createOnly(day: string, payload: Payload): Promise<void>;
  verify(day: string, payload: Payload): Promise<boolean>;
};

async function preparePilot(store: PilotStore, source: Source, day: string, now: Date) {
  const completeThrough = assertPilotDay(source.dataset, source.completedAt, now, day);
  if (await store.exists(day)) throw Error('PILOT_ALREADY_EXISTS');
  const data = await store.load(day);
  const prior = await store.prior(addDays(day, -1));
  const { report, proposals } = buildReport({ ...data, cadence: 'daily', start: day, end: day, cutoff: day, fresh: true, completeThrough, provisional: false, propose: false });
  if (proposals.length || report.proposalIds.length || report.narrativeSource !== 'template') throw Error('PILOT_NOT_LOCAL');
  if (prior) compareReport(report, prior);
  return report;
}

async function commitPilot(store: PilotStore, source: Source, day: string, report: Report) {
  const inputHash = createHash('sha256').update(JSON.stringify({ metrics: report.metrics, evidence: report.evidence, coverage: report.coverage, phase: report.phase, comparison: report.comparison })).digest('hex');
  const payload = { ...report, inputHash, sourceCompletedAt: source.completedAt as number };
  await store.createOnly(day, payload);
  if (!(await store.verify(day, payload))) throw Error('PILOT_VERIFY_FAILED');
}

// Coverage is not the same as a completed sync. The deterministic engine
// preserves unknowns rather than guessing historical targets/timestamps.
// Expose only anonymous counts, never individual records or metric values.
export async function diagnosePilotCoverage(store: PilotStore, source: Source, day: string, now = new Date()) {
  const report = await preparePilot(store, source, day, now);
  if (!store.revalidate) throw Error('PILOT_AI_REVALIDATION_REQUIRED');
  await store.revalidate(day);
  return { date: day, coverage: report.coverage, phase: report.phase,
    unknownHabitCount: report.evidence.filter(e => e.unknown > 0).length,
    unknownHabitOccurrences: report.evidence.reduce((sum, e) => sum + e.unknown, 0),
    unknownTaskCount: report.metrics.tasks.unknown ?? 0,
    modelCalls: 0, published: false };
}

export async function runPilot(store: PilotStore, source: Source, day: string, now = new Date()) {
  const report = await preparePilot(store, source, day, now);
  await commitPilot(store, source, day, report);
  return { published: true, date: day, source: 'template', coverage: report.coverage, modelCalls: 0, proposals: 0 };
}

// Explicit, narrow exception for the diagnosed single missing habit occurrence.
// Never relax the regular complete-coverage pilot or infer the missing result.
export function eligiblePartialPilot(report: Report) {
  return report.cadence === 'daily' && report.phase === 'final' && report.coverage === 'partial' &&
    report.evidence.filter(e => e.unknown > 0).length === 1 &&
    report.evidence.reduce((sum, e) => sum + e.unknown, 0) === 1 && (report.metrics.tasks.unknown ?? 0) === 0;
}

const partialNotice = 'Cobertura parcial: un compromiso de hábito no tiene evidencia suficiente. No se cuenta como cumplimiento ni como incumplimiento. ';

export async function runAiPilot(store: PilotStore, source: Source, day: string, review: (r: Report) => Promise<{ modelCalls: number; analysis: NonNullable<Report['analysis']> }>, now = new Date(), partialOnly = false, routed = false) {
  const report = await preparePilot(store, source, day, now);
  if (partialOnly ? !(routed?eligibleRoutedPartialPilot(report):eligiblePartialPilot(report)) : report.coverage !== 'complete' || report.phase !== 'final') throw Error('PILOT_AI_PARTIAL');
  if (!store.revalidate) throw Error('PILOT_AI_REVALIDATION_REQUIRED');
  await store.revalidate(day);
  const local = structuredClone(report);
  // The AI adapter only contributes narrative; metrics and proposals remain
  // from the deterministic report, even if the adapter mutates its argument.
  const generated = await review(structuredClone(report));
  if (generated.modelCalls !== 1 && !(routed && generated.modelCalls === 2)) throw Error('PILOT_AI_CALL_COUNT');
  const variant = generated.analysis.variants[0];
  const expectedModel=routed && generated.modelCalls===2?'gemini-3.1-flash-lite':'gemini-3.5-flash-lite';
  if (generated.analysis.variants.length > 1 || generated.analysis.related.length || generated.analysis.audit || (variant && variant.model !== expectedModel)) throw Error('PILOT_AI_UNEXPECTED_RESULT');
  if (variant) {
    local.summary = variant.summary; local.actions = variant.actions; local.narrativeSource = 'gemini';
    local.analysis = { variants: [variant], related: [], audit: '' };
  }
  if (partialOnly) {
    const notice=routed?'Cobertura parcial: tres compromisos de hábitos no tienen evidencia suficiente. No se cuentan como cumplimiento ni incumplimiento. ':partialNotice;
    local.summary = notice + local.summary.slice(0, 2000 - notice.length);
    if (local.analysis) local.analysis.variants = local.analysis.variants.map(v => ({ ...v, summary: notice + v.summary.slice(0, 2000 - notice.length) }));
  }
  await commitPilot(store, source, day, local);
  return { published: true, date: day, source: local.narrativeSource, coverage: local.coverage, modelCalls: generated.modelCalls, proposals: 0, aiValid: !!variant, ...(routed?{selectedModel:variant?.model??null,fallbackAttempted:generated.modelCalls===2}:{}) };
}

export function sourceMetadata(snapshot: DocumentSnapshot): Source {
  const value = snapshot.data();
  const stamp = value?.lastCompletedAt;
  return { dataset: value?.datasetId, completedAt: stamp instanceof Timestamp ? stamp.toMillis() : null, token: value?.writeToken };
}

export function assertCreateOnly(initial: Source, current: Source, day: string, exists: boolean, leaseUntil: unknown, now = new Date()) {
  assertPilotDay(current.dataset, current.completedAt, now, day);
  if (initial.dataset !== current.dataset || initial.completedAt !== current.completedAt || initial.token !== current.token) throw Error('PILOT_SYNC_CHANGED');
  if (exists) throw Error('PILOT_ALREADY_EXISTS');
  if (typeof leaseUntil === 'number' && leaseUntil > now.getTime()) throw Error('PILOT_BUSY');
}

// Only the exact daily report can be written. No AI adapter, proposals, leases,
// agent meter or scheduler are touched by this store.
export function firestorePilotStore(db: Firestore, owner: string, source: Source, phase: (name: string) => void = () => {}): PilotStore {
  const base = `users/${owner}/datasets/${source.dataset}`;
  const metaRef = doc(db, 'users', owner, 'meta', 'sync');
  const reportRef = (day: string) => doc(db, base, 'reports', `daily-${day}`);
  let reads = 0;
  const maxReads = 1800;
  function available(cap: number) {
    const remaining = Math.min(cap, maxReads - reads - 1);
    if (remaining < 1) throw Error('PILOT_READ_LIMIT');
    return remaining;
  }
  async function rows(kind: string, constraints: QueryConstraint[] = [], cap = 200): Promise<RecordRow[]> {
    phase(`pilot-read-${kind}`);
    const limitCount = available(cap);
    const snapshot = await getDocsFromServer(query(collection(db, base, kind), ...constraints, limit(limitCount + 1)));
    reads += snapshot.size;
    if (snapshot.size > limitCount) throw Error('PILOT_READ_LIMIT');
    return snapshot.docs.map(d => {
      const value = d.data();
      if (value.updatedAt instanceof Timestamp && value.updatedAt.toMillis() > (source.completedAt as number)) throw Error('PILOT_SYNC_CHANGED');
      return { ...value, id: d.id, data: { ...value.data, recordKey: value.recordKey } } as RecordRow;
    });
  }
  return {
    exists: async day => { phase('pilot-check-existing-report'); return (await getDocFromServer(reportRef(day))).exists(); },
    load: async day => {
      const range = [where('eventDay', '==', dayNumber(day))];
      const habits = await rows('habits');
      const accounts = await rows('accounts');
      // No queries on data.*: indexing of this private map is disabled.
      const tasks = tasksForPeriod(await rows('tasks', [], 1200), day, day);
      const logs = await rows('habit_logs', range, 1200);
      const sessions = await rows('focus_sessions', range, 1200);
      const transactions = await rows('transactions', range, 1200);
      const journal = await rows('journal_metrics', range, 1200);
      phase('pilot-read-habitPolicies');
      const policyCap = available(200);
      const snapshot = await getDocsFromServer(query(collection(db, base, 'habitPolicies'), limit(policyCap + 1)));
      reads += snapshot.size;
      if (snapshot.size > policyCap) throw Error('PILOT_READ_LIMIT');
      const policies = Object.fromEntries(snapshot.docs.map(d => [d.id, d.data() as Policy]));
      return { habits, accounts, tasks, logs, sessions, transactions, journal, policies };
    },
    prior: async day => {
      phase('pilot-read-prior-report');
      const prior = await getDocFromServer(reportRef(day));
      return prior.exists() ? prior.data() as Report : undefined;
    },
    revalidate: async day => {
      phase('pilot-ai-revalidate-source');
      const active = await getDocFromServer(metaRef);
      const previous = await getDocFromServer(reportRef(day));
      const lease = await getDocFromServer(doc(db, base, 'agentState', 'current'));
      assertCreateOnly(source, sourceMetadata(active), day, previous.exists(), lease.data()?.leaseUntil);
    },
    createOnly: async (day, payload) => {
      phase('pilot-transaction-create-only');
      await runTransaction(db, async tx => {
        const active = await tx.get(metaRef);
        const previous = await tx.get(reportRef(day));
        const lease = await tx.get(doc(db, base, 'agentState', 'current'));
        assertCreateOnly(source, sourceMetadata(active), day, previous.exists(), lease.data()?.leaseUntil);
        tx.set(reportRef(day), { ...payload, generatedAt: serverTimestamp() });
      });
    },
    verify: async (day, payload) => {
      phase('pilot-verify-published-report');
      const remote = await getDocFromServer(reportRef(day));
      const saved = remote.data();
      if (!remote.exists() || !saved || !(saved.generatedAt instanceof Timestamp)) return false;
      const { generatedAt: _timestamp, ...content } = saved;
      return isDeepStrictEqual(content, payload);
    },
  };
}
