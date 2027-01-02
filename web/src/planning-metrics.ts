import type { DailyReview } from './daily-agenda';

export type LinkedFocus = {
  key:string; title:string; day:string; estimate:number; reserved:number; effectiveMs:number; startedAt:number; id:string;
};

export function readLinkedFocus(row: { id:string; data?:Record<string, unknown>; deleted?:boolean }): LinkedFocus | null {
  const raw = row.data;
  if (row.deleted || !raw || !raw.completedAtEpoch || typeof raw.activityKey !== 'string' ||
      typeof raw.activityTitle !== 'string' || typeof raw.agendaDay !== 'string' ||
      !/^\d{4}-\d{2}-\d{2}$/.test(raw.agendaDay)) return null;
  const estimate = Number(raw.activityEstimate), reserved = Number(raw.activityReserved);
  const effectiveMs = Number(raw.actualDurationMs), startedAt = Number(raw.startedAtEpoch ?? raw.completedAtEpoch);
  if (raw.activityEstimate == null || raw.activityReserved == null || !Number.isInteger(estimate) || estimate < 1 || estimate > 1440 ||
      !Number.isInteger(reserved) || reserved < 0 || reserved > 1440 ||
      !Number.isFinite(effectiveMs) || effectiveMs <= 0 || !Number.isFinite(startedAt)) return null;
  return { key:raw.activityKey, title:raw.activityTitle, day:raw.agendaDay, estimate, reserved, effectiveMs, startedAt, id:row.id };
}

export type FocusTotal = LinkedFocus & { runs:number };

export function focusTotals(rows: readonly LinkedFocus[], from: string, to: string) {
  const totals = new Map<string, FocusTotal>();
  rows.filter(row => row.day >= from && row.day < to)
    .sort((a,b) => a.startedAt - b.startedAt || a.id.localeCompare(b.id)).forEach(row => {
      const key = row.day + '/' + row.key;
      const total = totals.get(key);
      if (total) {
        total.effectiveMs += row.effectiveMs;
        total.runs++;
      } else totals.set(key, {...row, runs:1});
    });
  return [...totals.values()];
}

export function closedMetrics(reviews: readonly DailyReview[]) {
  const completed = reviews.reduce((sum, row) => sum + row.completed, 0);
  return {
    completed, known: completed + reviews.reduce((sum,row) => sum + row.pending, 0),
    measured: reviews.filter(row => row.overloadMinutes != null).length,
    overloaded: reviews.filter(row => (row.overloadMinutes ?? 0) > 0).length,
  };
}

export function planningAdvice(capacity: { free:number; excess:number } | undefined, priority: string | undefined, moves: number | null) {
  const items: string[] = [];
  if (capacity && capacity.excess > 0) items.push(`Libera o reprograma ${capacity.excess} min para que la agenda quepa en tu jornada.`);
  if (capacity && priority) items.push(`Prioriza «${priority}». Quedan ${capacity.free} min disponibles en la jornada.`);
  if (moves) items.push(`Revisa las ${moves} reprogramaciones del período antes de volver a mover actividades.`);
  return items;
}
