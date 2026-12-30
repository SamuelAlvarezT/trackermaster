import { describe, expect, it, vi } from 'vitest';
import { assertCreateOnly, diagnosePilotCoverage, firestorePilotStore, runAiPilot, runPilot, type PilotData } from '../../agent/pilot-create';
import { Timestamp, type Firestore } from 'firebase/firestore';
import { buildReport, dayNumber, tasksForPeriod, type RecordRow } from './engine';

const transport = vi.hoisted(() => ({ transaction: vi.fn(), serverRead: vi.fn(), collectionRead: vi.fn(), set: vi.fn(), where: vi.fn((field: string, op: string, value: unknown) => ({ field, op, value })) }));
vi.mock('firebase/firestore', async importOriginal => {
  const actual = await importOriginal<typeof import('firebase/firestore')>();
  return { ...actual,
    doc: (_db: unknown, ...path: string[]) => path.join('/'),
    collection: (_db: unknown, ...path: string[]) => path.join('/'),
    query: (path: string, ...constraints: unknown[]) => ({ path, constraints }),
    where: transport.where,
    limit: (count: number) => ({ limit: count }),
    getDocsFromServer: transport.collectionRead,
    runTransaction: transport.transaction,
    getDocFromServer: transport.serverRead,
    serverTimestamp: () => 'server timestamp sentinel',
  };
});

const day = '2026-12-23';
const now = new Date('2026-12-24T23:00:00Z');
const source = { dataset: 'dummy', completedAt: now.getTime() - 3600000, token: 'test' };
const fixture: PilotData = { habits: [], accounts: [], tasks: [], logs: [], transactions: [], journal: [], policies: {}, sessions: [{ id: 'focus', revision: 1, eventDay: dayNumber(day), data: { actualSeconds: 1800 } }] };
function store() {
  return { exists: vi.fn(async (_day: string) => false), load: vi.fn(async (_day: string) => fixture), prior: vi.fn(async (_day: string) => undefined), revalidate: vi.fn(async (_day: string) => {}), createOnly: vi.fn(async (_day: string, _payload: unknown) => {}), verify: vi.fn(async (_day: string, _payload: unknown) => true) };
}
describe('local daily pilot creation', () => {
  it('creates and verifies just one closed-day report with local narrative and no proposals', async () => {
    const s = store();
    const result = await runPilot(s, source, day, now);
    expect(result).toEqual({ published: true, date: day, source: 'template', coverage: 'complete', modelCalls: 0, proposals: 0 });
    expect(s.createOnly).toHaveBeenCalledTimes(1);
    const payload = s.createOnly.mock.calls[0][1];
    expect(payload).toMatchObject({ id: `daily-${day}`, cadence: 'daily', phase: 'final', narrativeSource: 'template', proposalIds: [], metrics: { focusSeconds: 1800 }, sourceCompletedAt: source.completedAt });
    expect(s.verify).toHaveBeenCalledWith(day, payload);
  });
  it('stops before loading metrics when the target report exists', async () => {
    const s = store(); s.exists.mockResolvedValue(true);
    await expect(runPilot(s, source, day, now)).rejects.toThrow('PILOT_ALREADY_EXISTS');
    expect(s.load).not.toHaveBeenCalled(); expect(s.createOnly).not.toHaveBeenCalled();
  });
  it('stops before any access if the date or source is not eligible', async () => {
    for (const invalid of ['2026-12-24', '2026-12-01', '2026-02-30', 'bad']) {
      const s = store();
      await expect(runPilot(s, source, invalid, now)).rejects.toThrow('PILOT_DAY_NOT_AVAILABLE');
      expect(s.exists).not.toHaveBeenCalled();
    }
    const s = store();
    await expect(runPilot(s, { ...source, completedAt: 0 }, day, now)).rejects.toThrow('PILOT_DAY_NOT_AVAILABLE');
    expect(s.exists).not.toHaveBeenCalled();
  });
  it('does not write after a read-limit failure and does not claim unverified delivery', async () => {
    const s = store(); s.load.mockRejectedValue(Error('PILOT_READ_LIMIT'));
    await expect(runPilot(s, source, day, now)).rejects.toThrow('PILOT_READ_LIMIT');
    expect(s.createOnly).not.toHaveBeenCalled();
    const unverified = store(); unverified.verify.mockResolvedValue(false);
    await expect(runPilot(unverified, source, day, now)).rejects.toThrow('PILOT_VERIFY_FAILED');
    expect(unverified.createOnly).toHaveBeenCalledTimes(1);
  });
  it('transaction gate rejects an existing report, changed sync or active lease', () => {
    expect(() => assertCreateOnly(source, source, day, false, 0, now)).not.toThrow();
    expect(() => assertCreateOnly(source, source, day, true, 0, now)).toThrow('PILOT_ALREADY_EXISTS');
    expect(() => assertCreateOnly(source, { ...source, token: 'changed' }, day, false, 0, now)).toThrow('PILOT_SYNC_CHANGED');
    expect(() => assertCreateOnly(source, { ...source, dataset: 'different' }, day, false, 0, now)).toThrow('PILOT_SYNC_CHANGED');
    expect(() => assertCreateOnly(source, source, day, false, now.getTime() + 1000, now)).toThrow('PILOT_BUSY');
  });
  it('Firestore adapter writes only the selected report, rejects a race and verifies all content', async () => {
    const s = store(); await runPilot(s, source, day, now);
    const payload = s.createOnly.mock.calls[0][1] as Parameters<ReturnType<typeof firestorePilotStore>['createOnly']>[1];
    const adapter = firestorePilotStore({} as Firestore, 'owner', source);
    let existing = false;
    const meta = { datasetId: source.dataset, lastCompletedAt: Timestamp.fromMillis(source.completedAt), writeToken: source.token };
    // Use the real current clock for transaction revalidation, not the fixed fixture clock.
    vi.useFakeTimers(); vi.setSystemTime(now);
    try {
      transport.set.mockClear();
      transport.transaction.mockImplementation(async (_db, callback) => callback({
        get: async (path: string) => path.endsWith('/meta/sync') ? { data: () => meta } : path.endsWith('/agentState/current') ? { data: () => undefined } : { exists: () => existing },
        set: transport.set,
      }));
      await adapter.createOnly(day, payload);
      expect(transport.set).toHaveBeenCalledTimes(1);
      expect(transport.set).toHaveBeenCalledWith(`users/owner/datasets/dummy/reports/daily-${day}`, { ...payload, generatedAt: 'server timestamp sentinel' });
      existing = true;
      await expect(adapter.createOnly(day, payload)).rejects.toThrow('PILOT_ALREADY_EXISTS');
      expect(transport.set).toHaveBeenCalledTimes(1);
      const saved = { ...payload, generatedAt: Timestamp.fromMillis(now.getTime()) };
      transport.serverRead.mockResolvedValue({ exists: () => true, data: () => saved });
      expect(await adapter.verify(day, payload)).toBe(true);
      transport.serverRead.mockResolvedValue({ exists: () => true, data: () => ({ ...saved, summary: 'changed' }) });
      expect(await adapter.verify(day, payload)).toBe(false);
    } finally { vi.useRealTimers(); }
  });
  it('reads tasks once without private-field indexes, preserving daily metrics and the cap', async () => {
    const task = (id: string, plannedDate: string, completed: unknown, deleted = false): RecordRow => ({ id, revision: 1, eventDay: dayNumber(day), deleted, data: { plannedDate, completed, completedAtEpoch: completed === '1' ? Date.parse(day + 'T15:00Z') : null } });
    const tasks = [task('done', day, '1'), task('missed', day, '0'), task('unplanned', '', '0'), task('unplanned-completed', '', '1'), task('future', '2026-12-25', '0'), task('past', '2026-12-22', '0'), task('deleted', day, '0', true)];
    const selected = tasksForPeriod(tasks, day, day);
    expect(selected.map(t => t.id)).toEqual(['done', 'missed', 'unplanned']);
    const input = { ...fixture, cadence: 'daily' as const, start: day, end: day, cutoff: day, fresh: true };
    expect(buildReport({ ...input, tasks: selected }).report.metrics.tasks).toEqual(buildReport({ ...input, tasks }).report.metrics.tasks);
    transport.collectionRead.mockClear(); transport.where.mockClear();
    transport.collectionRead.mockImplementation(async ({ path }) => {
      const docs = path.endsWith('/tasks') ? tasks.map(t => ({ id: t.id, data: () => t })) : [];
      return { size: docs.length, docs };
    });
    const adapter = firestorePilotStore({} as Firestore, 'owner', source);
    const loaded = await adapter.load(day);
    expect(loaded.tasks.map(t => t.id)).toEqual(selected.map(t => t.id));
    const taskReads = transport.collectionRead.mock.calls.filter(([q]) => q.path.endsWith('/tasks'));
    expect(taskReads).toHaveLength(1);
    expect(taskReads[0][0].constraints).toEqual([{ limit: 1201 }]);
    expect(transport.where.mock.calls.every(([field]) => field === 'eventDay')).toBe(true);
    transport.collectionRead.mockImplementation(async ({ path }) => ({ size: path.endsWith('/tasks') ? 1201 : 0, docs: [] }));
    await expect(firestorePilotStore({} as Firestore, 'owner', source).load(day)).rejects.toThrow('PILOT_READ_LIMIT');
  });
  it('publishes one AI narrative but never allows the adapter to alter source metrics or proposals', async () => {
    const s = store();
    const review = vi.fn(async (r: ReturnType<typeof buildReport>['report']) => {
      r.metrics.focusSeconds = 999999; r.proposalIds.push('unexpected');
      return { modelCalls: 1, analysis: { variants: [{ model: 'gemini-3.5-flash-lite', summary: 'Resumen ficticio.', actions: ['Revisa prioridades.'] }], related: [], audit: '' } };
    });
    expect(await runAiPilot(s, source, day, review, now)).toMatchObject({ published: true, source: 'gemini', coverage: 'complete', modelCalls: 1, proposals: 0, aiValid: true });
    expect(s.revalidate).toHaveBeenCalledWith(day);
    expect(s.createOnly.mock.calls[0][1]).toMatchObject({ narrativeSource: 'gemini', summary: 'Resumen ficticio.', metrics: { focusSeconds: 1800 }, proposalIds: [] });
  });
  it('does not contact the model when source revalidation fails or coverage is partial', async () => {
    const s = store();
    const review = vi.fn();
    s.revalidate.mockRejectedValue(Error('PILOT_SYNC_CHANGED'));
    await expect(runAiPilot(s, source, day, review, now)).rejects.toThrow('PILOT_SYNC_CHANGED');
    expect(review).not.toHaveBeenCalled(); expect(s.createOnly).not.toHaveBeenCalled();
    const partial = store();
    partial.load.mockResolvedValue({ ...fixture, tasks: [{ id: 'completed-without-time', revision: 1, eventDay: dayNumber(day), data: { plannedDate: day, completed: '1' } }] });
    await expect(runAiPilot(partial, source, day, review, now)).rejects.toThrow('PILOT_AI_PARTIAL');
    expect(review).not.toHaveBeenCalled(); expect(partial.createOnly).not.toHaveBeenCalled();
  });
  it('preserves the local summary after exactly one failed request and refuses zero-call publication', async () => {
    const s = store();
    const analysis = { variants: [], related: [], audit: '' };
    expect(await runAiPilot(s, source, day, async () => ({ modelCalls: 1, analysis }), now)).toMatchObject({ source: 'template', modelCalls: 1, aiValid: false });
    const blocked = store();
    await expect(runAiPilot(blocked, source, day, async () => ({ modelCalls: 0, analysis }), now)).rejects.toThrow('PILOT_AI_CALL_COUNT');
    expect(blocked.createOnly).not.toHaveBeenCalled();
  });
    it('accepts only the routed fallback after two calls without modifying deterministic metrics',async()=>{
      const s=store();
      const review=async()=>({modelCalls:2,analysis:{variants:[{model:'gemini-3.1-flash-lite',summary:'Resumen ficticio.',actions:[]}],related:[],audit:''}});
      expect(await runAiPilot(s,source,day,review,now,false,true)).toMatchObject({published:true,selectedModel:'gemini-3.1-flash-lite',fallbackAttempted:true,modelCalls:2,proposals:0});
      expect(s.createOnly.mock.calls[0][1]).toMatchObject({metrics:{focusSeconds:1800},proposalIds:[]});
      const blocked=store();await expect(runAiPilot(blocked,source,day,review,now)).rejects.toThrow('PILOT_AI_CALL_COUNT');expect(blocked.createOnly).not.toHaveBeenCalled();
      const wrong=store();await expect(runAiPilot(wrong,source,day,async()=>({modelCalls:1,analysis:(await review()).analysis}),now,false,true)).rejects.toThrow('PILOT_AI_UNEXPECTED_RESULT');expect(wrong.createOnly).not.toHaveBeenCalled();
    });
  it('diagnoses partial evidence with only aggregate unknown counts and never writes', async () => {
    const s = store();
    s.load.mockResolvedValue({ ...fixture,
      habits: [{ id: 'PRIVATE-HABIT-ID', revision: 1, eventDay: 0, data: { id: 'private-id', name: 'PRIVATE-HABIT', scheduleType: 'DAILY', progressType: 'TIMER', targetDurationMs: '60000' } }],
      tasks: [{ id: 'PRIVATE-TASK-ID', revision: 1, eventDay: dayNumber(day), data: { plannedDate: day, completed: '1', title: 'PRIVATE-TASK' } }] });
    const result = await diagnosePilotCoverage(s, source, day, now);
    expect(result).toEqual({ date: day, coverage: 'partial', phase: 'final', unknownHabitCount: 1, unknownHabitOccurrences: 1, unknownTaskCount: 1, modelCalls: 0, published: false });
    expect(JSON.stringify(result)).not.toContain('PRIVATE');
    expect(s.revalidate).toHaveBeenCalledWith(day);
    expect(s.createOnly).not.toHaveBeenCalled(); expect(s.verify).not.toHaveBeenCalled();
    const complete = store();
    expect(await diagnosePilotCoverage(complete, source, day, now)).toMatchObject({ coverage: 'complete', unknownHabitCount: 0, unknownTaskCount: 0, modelCalls: 0, published: false });
  });
  it('allows only an explicitly selected single-unknown habit pilot, retaining partial coverage and uncertainty', async () => {
    const habit: RecordRow = { id: 'missing', revision: 1, eventDay: 0, data: { id: 'missing', scheduleType: 'DAILY', progressType: 'TIMER', targetDurationMs: '60000' } };
    const s = store(); s.load.mockResolvedValue({ ...fixture, habits: [habit] });
    const review = vi.fn(async () => ({ modelCalls: 1, analysis: { variants: [{ model: 'gemini-3.5-flash-lite', summary: 'Solo revisar los datos disponibles.', actions: [] }], related: [], audit: '' } }));
    await expect(runAiPilot(s, source, day, review, now)).rejects.toThrow('PILOT_AI_PARTIAL');
    expect(review).not.toHaveBeenCalled();
    expect(await runAiPilot(s, source, day, review, now, true)).toMatchObject({ coverage: 'partial', source: 'gemini', proposals: 0, modelCalls: 1 });
    const payload = s.createOnly.mock.calls[0][1];
    expect(payload).toMatchObject({ coverage: 'partial', evidence: [{ eligible: 0, completed: 0, unknown: 1 }], proposalIds: [], summary: expect.stringContaining('No se cuenta como cumplimiento ni como incumplimiento'), analysis: { variants: [{ summary: expect.stringContaining('Cobertura parcial') }] } });
    for (const data of [fixture, { ...fixture, habits: [habit, { ...habit, id: 'other' }] }, { ...fixture, habits: [habit], tasks: [{ id: 'task', revision: 1, eventDay: dayNumber(day), data: { plannedDate: day, completed: '1' } }] }]) {
      const invalid = store(); invalid.load.mockResolvedValue(data); review.mockClear();
      await expect(runAiPilot(invalid, source, day, review, now, true)).rejects.toThrow('PILOT_AI_PARTIAL');
      expect(review).not.toHaveBeenCalled(); expect(invalid.createOnly).not.toHaveBeenCalled();
    }
  });
  it('publishes the exceptional Dec25 routed partial report with the deterministic warning and no proposals',async()=>{
    const date='2026-12-25', time=new Date('2026-12-26T12:00:00Z'), synced={...source,completedAt:time.getTime()-3600000};
    const habits=[1,2,3].map(i=>({id:`h${i}`,revision:1,eventDay:0,data:{id:`h${i}`,scheduleType:'DAILY',progressType:'TIMER',targetDurationMs:'60000'}}));
    const s=store();s.load.mockResolvedValue({...fixture,habits});
    const review=vi.fn(async()=>({modelCalls:2,analysis:{variants:[{model:'gemini-3.1-flash-lite',summary:'Datos evaluables.',actions:[]}],related:[],audit:''}}));
    await expect(runAiPilot(s,synced,date,review,time,false,true)).rejects.toThrow('PILOT_AI_PARTIAL');expect(review).not.toHaveBeenCalled();
    await expect(runAiPilot(s,synced,date,review,time,true,true)).resolves.toMatchObject({published:true,coverage:'partial',modelCalls:2,selectedModel:'gemini-3.1-flash-lite',proposals:0});
    expect(s.createOnly.mock.calls[0][1]).toMatchObject({coverage:'partial',proposalIds:[],summary:expect.stringContaining('tres compromisos'),analysis:{variants:[{summary:expect.stringContaining('Cobertura parcial')}]}});
  });
});
