import { localDay, type Report } from '../assistant/engine.ts';

export const BRAVE_ADVICE_PATH = '/__trackmaster/brave-advice';
export const BRAVE_ADVICE_MAX_BYTES = 24000;
export const BRAVE_ADVICE_MAX_TABS = 8;
export const BRAVE_ADVICE_NOTE_LIMIT = 2400;
export const BRAVE_ADVICE_REPORT_TEXT_LIMIT = 1800;

const topics = ['Aprendizaje', 'Desarrollo', 'Investigación e IA', 'Documentos'] as const;
const braveCounts = ['tabs', 'grouped', 'duplicateTabs', 'inactive', 'groupable', 'bookmarks', 'duplicateBookmarks', 'sortableFolders'] as const;
const reportCounts = ['focusMinutes', 'tasksPlanned', 'tasksCompleted', 'tasksMissed', 'tasksUnknown', 'habitsCompleted', 'habitsEligible', 'habitsUnknown'] as const;

export type BraveSummary = Record<typeof braveCounts[number], number> & {
  at: number;
  projects: { name: string; count: number }[];
};

type AdviceReport = Record<typeof reportCounts[number], number> & {
  cadence: Report['cadence'];
  phase: Report['phase'];
  coverage: Report['coverage'];
  braveSnapshot: 'before' | 'within' | 'after';
};

export type BraveAdviceContext = {
  brave: Record<typeof braveCounts[number], number> & { topics: Record<typeof topics[number], number> };
  report?: AdviceReport;
  tabs?: BraveAdviceTab[];
  note?: string;
  reportText?: string;
  organized?: true;
};

export type BraveAdviceTab = { title: string; url: string };

export type BraveAdviceResult =
  | { status: 'ok'; model: string; summary: string; actions: string[] }
  | { status: 'busy' | 'disabled' | 'quota' | 'credentials' | 'unavailable' | 'invalid' };

export function makeBraveAdviceContext(summary: BraveSummary, report?: Report): BraveAdviceContext {
  const brave = {
    tabs: summary.tabs, grouped: summary.grouped, duplicateTabs: summary.duplicateTabs,
    inactive: summary.inactive, groupable: summary.groupable, bookmarks: summary.bookmarks,
    duplicateBookmarks: summary.duplicateBookmarks, sortableFolders: summary.sortableFolders,
    topics: Object.fromEntries(topics.map(topic => [topic, summary.projects.find(project => project.name === topic)?.count ?? 0])),
  } as BraveAdviceContext['brave'];
  if (!report) return { brave };

  const snapshot = localDay(new Date(summary.at));
  const tasks = report.metrics.tasks;
  return { brave, report: {
    cadence: report.cadence, phase: report.phase, coverage: report.coverage,
    braveSnapshot: snapshot < report.periodStart ? 'before' : snapshot > report.periodEnd ? 'after' : 'within',
    focusMinutes: Math.round(report.metrics.focusSeconds / 60),
    tasksPlanned: tasks.planned, tasksCompleted: tasks.completed, tasksMissed: tasks.missed, tasksUnknown: tasks.unknown ?? 0,
    habitsCompleted: report.evidence.reduce((total, habit) => total + habit.completed, 0),
    habitsEligible: report.evidence.reduce((total, habit) => total + habit.eligible, 0),
    habitsUnknown: report.evidence.reduce((total, habit) => total + habit.unknown, 0),
  } };
}

function object(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw Error('INVALID_BRAVE_CONTEXT');
  return value as Record<string, unknown>;
}

function counts<K extends string>(source: Record<string, unknown>, keys: readonly K[]): Record<K, number> {
  return Object.fromEntries(keys.map(key => {
    const value = source[key];
    if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 0 || value > 1_000_000) throw Error('INVALID_BRAVE_CONTEXT');
    return [key, value];
  })) as Record<K, number>;
}

function choice<T extends string>(value: unknown, allowed: readonly T[]): T {
  const match = allowed.find(option => option === value);
  if (!match) throw Error('INVALID_BRAVE_CONTEXT');
  return match;
}

export function braveAdviceTab(value: unknown): BraveAdviceTab | undefined {
  try {
    const tab = object(value);
    if (typeof tab.url !== 'string' || typeof tab.title !== 'string') return;
    const url = new URL(tab.url);
    if (url.protocol !== 'http:' && url.protocol !== 'https:') return;
    const address = url.origin + url.pathname;
    return { url: address.length <= 500 ? address : url.origin, title: tab.title.trim().slice(0, 180) };
  } catch { return; }
}

function optionalText(value: unknown, limit: number): string | undefined {
  if (value === undefined) return;
  if (typeof value !== 'string' || value.length > limit) throw Error('INVALID_BRAVE_CONTEXT');
  return value.trim() || undefined;
}

export function readBraveAdviceContext(value: unknown): BraveAdviceContext {
  const input = object(value);
  const snapshot = object(input.brave);
  const brave = { ...counts(snapshot, braveCounts), topics: counts(object(snapshot.topics), topics) };
  const context: BraveAdviceContext = { brave };

  if (input.tabs !== undefined) {
    if (!Array.isArray(input.tabs) || input.tabs.length > BRAVE_ADVICE_MAX_TABS) throw Error('INVALID_BRAVE_CONTEXT');
    context.tabs = input.tabs.map(tab => {
      const safe = braveAdviceTab(tab);
      if (!safe) throw Error('INVALID_BRAVE_CONTEXT');
      return safe;
    });
  }
  context.note = optionalText(input.note, BRAVE_ADVICE_NOTE_LIMIT);
  if (input.organized === true) context.organized = true;
  if (input.report === undefined) return context;

  const report = object(input.report);
  context.report = {
    ...counts(report, reportCounts),
    cadence: choice(report.cadence, ['daily', 'weekly', 'monthly']),
    phase: choice(report.phase, ['final', 'provisional']),
    coverage: choice(report.coverage, ['complete', 'partial']),
    braveSnapshot: choice(report.braveSnapshot, ['before', 'within', 'after']),
  };
  context.reportText = optionalText(input.reportText, BRAVE_ADVICE_REPORT_TEXT_LIMIT);
  return context;
}
