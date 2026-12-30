export type CalendarView = 'day' | 'week' | 'month';
export type Repeat = 'daily' | 'weekdays' | 'weekly' | 'monthly';
export type CalendarCategory = 'general' | 'study' | 'work' | 'rest';
export const calendarCategories: Record<CalendarCategory, string> = {
  general: 'General', study: 'Estudio', work: 'Trabajo', rest: 'Descanso',
};
export const repeatLabels: Record<Repeat, string> = {
  daily: 'Cada día', weekdays: 'De lunes a viernes', weekly: 'Cada semana', monthly: 'Cada mes',
};
export const viewLabels: Record<CalendarView, string> = { day:'Día', week:'Semana', month:'Mes' };

export type TimedBlock = {start:number;minutes:number};
type Schedule = {day:string;until?:string;repeat:Repeat;skipped:readonly string[]};
export const calendarDate = (day: string) => new Date(day + 'T12:00:00Z');
const dayString = (date: Date) => date.toISOString().slice(0, 10);
export const shiftCalendarDay = (day:string, amount:number) => dayString(new Date(+calendarDate(day) + amount * 86_400_000));
export const startOfWeek = (day:string) => shiftCalendarDay(day,-((calendarDate(day).getUTCDay()+6)%7));

export function moveCalendar(day:string, view:CalendarView, amount:number) {
  if (view !== 'month') return shiftCalendarDay(day, amount * (view === 'day' ? 1 : 7));
  const target = calendarDate(day);
  const originalDay = target.getUTCDate();
  target.setUTCDate(1);
  target.setUTCMonth(target.getUTCMonth() + amount + 1, 0);
  target.setUTCDate(Math.min(originalDay, target.getUTCDate()));
  return dayString(target);
}

export function calendarRange(day:string, view:CalendarView) {
  let start = day;
  let end = shiftCalendarDay(day,1);
  if (view === 'week') {
    start = startOfWeek(day);
    end = shiftCalendarDay(start,7);
  }
  if (view === 'month') {
    const first = day.slice(0,7) + '-01';
    const next = moveCalendar(first,'month',1);
    start = startOfWeek(first);
    end = startOfWeek(next) === next ? next : shiftCalendarDay(startOfWeek(next),7);
  }
  const days: string[] = [];
  for (let current = start; current < end; current = shiftCalendarDay(current,1)) days.push(current);
  return {start,end,days};
}

export function occursOn(schedule: Schedule, day: string) {
  if (day < schedule.day || schedule.until && day > schedule.until || schedule.skipped.includes(day)) return false;
  const date = calendarDate(day);
  switch (schedule.repeat) {
    case 'daily': return true;
    case 'weekdays': return date.getUTCDay() >= 1 && date.getUTCDay() <= 5;
    case 'weekly': return date.getUTCDay() === calendarDate(schedule.day).getUTCDay();
    case 'monthly': return date.getUTCDate() === calendarDate(schedule.day).getUTCDate();
  }
}

export function calendarFreeSlots(blocks: readonly TimedBlock[], from: number, until: number) {
  if (!Number.isInteger(from) || !Number.isInteger(until) || from < 0 || from >= until || until > 1440) return [];
  const slots: {start:number;end:number}[] = [];
  let cursor = from;
  for (const block of [...blocks].filter(block => block.minutes > 0).sort((a,b) => a.start - b.start)) {
    if (block.start >= until) break;
    if (block.start > cursor) slots.push({start:cursor,end:block.start});
    cursor = Math.max(cursor,Math.min(until,block.start+block.minutes));
  }
  if (cursor < until) slots.push({start:cursor,end:until});
  return slots;
}

export function calendarOverlap(a: TimedBlock, b: TimedBlock) {
  return a.start < b.start + b.minutes && b.start < a.start + a.minutes;
}
