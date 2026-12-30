import { addDays, localDay } from '../src/assistant/engine.ts';

// A pilot can only use a synchronized, closed day without an existing report.
// The caller point-reads report existence; never return the document contents.
export async function checkPilot(
  dataset: unknown, completedAt: unknown, now: Date,
  reportExists: (day: string) => Promise<boolean>,
) {
  const { fresh, completeThrough } = pilotWindow(dataset, completedAt, now);
  let candidate: string | null = null;
  if (completeThrough) {
    for (let offset = 0; offset < 7; offset++) {
      const day = addDays(completeThrough, -offset);
      if (!(await reportExists(day))) { candidate = day; break; }
    }
  }
  return { connected: true, fresh, completeThrough, candidate, modelCalls: 0, published: false };
}

export function pilotWindow(dataset: unknown, completedAt: unknown, now: Date) {
  if (typeof dataset !== 'string' || !dataset.trim() || dataset.includes('/') || dataset === '.' || dataset === '..') {
    throw new Error('Invalid active dataset');
  }
  const age = typeof completedAt === 'number' ? now.getTime() - completedAt : NaN;
  const fresh = Number.isFinite(age) && age >= -300000 && age < 86400000;
  const yesterday = addDays(localDay(now), -1);
  const syncedThrough = fresh ? addDays(localDay(new Date(completedAt as number)), -1) : null;
  const completeThrough = syncedThrough && syncedThrough > yesterday ? yesterday : syncedThrough;
  return { fresh, completeThrough };
}

export function assertPilotDay(dataset: unknown, completedAt: unknown, now: Date, day: string) {
  const { fresh, completeThrough } = pilotWindow(dataset, completedAt, now);
  if (!/^\d{4}-\d{2}-\d{2}$/.test(day) || !Number.isFinite(Date.parse(day + 'T00:00Z')) || addDays(day, 0) !== day || !fresh || !completeThrough || day > completeThrough || day < addDays(completeThrough, -6)) {
    throw Error('PILOT_DAY_NOT_AVAILABLE');
  }
  return completeThrough;
}
