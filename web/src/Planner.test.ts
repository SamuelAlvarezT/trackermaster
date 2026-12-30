import { expect, it, vi } from 'vitest';
import { dependsOn, horizon, lanes, openSlots, taskRows } from './Planner';
import { agendaCapacity, orderedChoices } from './daily-agenda';
import { calendarRange, moveCalendar, occursOn } from './planning-calendar';

it('uses calendar dates across year boundaries and preserves midnight deadlines', () => {
  const day = '2026-12-30';
  expect(['','2026-12-29',day,'2027-01-06','2027-01-07'].map(d => horizon(d,day)))
    .toEqual(['Sin fecha','Vencidas','Ese día','Próximos 7 días','Más adelante']);
  expect(taskRows({id:'5',title:'Curso',plannedTimeMinutes:'0'})[0].time).toBe('00:00');
  expect(horizon('2026-12-24', '2026-12-05')).toBe('Resto del mes');
});

it('shares width only when blocks overlap and reuses a released lane', () => {
  const result = lanes([{start:50,minutes:30},{start:0,minutes:20},{start:10,minutes:40},{start:20,minutes:10}]);
  expect(result.map(x => [x.lane,x.count])).toEqual([[0,2],[1,2],[0,2],[0,1]]);
});

vi.mock('./firebase', () => ({ database: null }));

it('keeps the same step identity when completion changes and distinguishes identical names', () => {
  const task = { id: '24', title: 'Presentación', subtasksJson: 'Revisar\u001ffalse\u001eRevisar\u001ftrue' };
  const rows = taskRows(task);
  expect(rows.map(r => r.id)).toEqual(['24','24_slegacy-0','24_slegacy-1']);
  expect(rows.map(r => r.legacyId)).toEqual(['24','24_0','24_1']);
  expect(rows[2].done).toBe(true);
  expect(taskRows({...task, subtasksJson: task.subtasksJson.replace('false','true')})[1].id).toBe('24_slegacy-0');
  const estimated = taskRows({...task, estimatedMinutes:'60',
    subtasksJson: ['Revisar', 'false', 'ai', 'persisted-id', '', '12'].join('\u001f')});
  expect(estimated.map(r => [r.id, r.estimate])).toEqual([['24',60],['24_spersisted-id',12]]);
  expect(taskRows({...task, estimatedMinutes:'60'})[1].estimate).toBeNull();
});

it('recognizes transitive dependencies using exact task identifiers', () => {
  const graph = new Map([
    ['9007199254740993', {prerequisites:['3']}],
    ['3', {prerequisites:['11']}],
    ['11', {prerequisites:[]}],
  ]);
  expect(dependsOn('9007199254740993', '11', graph)).toBe(true);
  expect(dependsOn('9007199254740993', '9007199254740992', graph)).toBe(false);
});

it('subtracts the union of occupied times and clips commitments to the workday', () => {
  expect(openSlots([{start:540,minutes:60},{start:450,minutes:50},{start:570,minutes:40},
    {start:1080,minutes:50}],480,1080)).toEqual(['08:20–09:00','10:10–18:00']);
});

it('reports overload when overlapping reservations cannot cover pending effort', () => {
  expect(agendaCapacity([{activity:'step',minutes:45}], [
    {activity:'step',start:470,minutes:40},
    {activity:'step',start:500,minutes:10},
    {activity:'',start:500,minutes:30},
  ], [480,540])).toEqual({occupied:50,unreserved:25,free:0,excess:15});
  expect(agendaCapacity([], [], [600,480])).toBeNull();
});

it('keeps the selected order and appends new choices after the saved order', () => {
  const entries = ['new','first','second'].map(id => ({id}));
  expect(orderedChoices(entries,['deleted','second','first']).map(choice => choice.id))
    .toEqual(['second','first','new']);
  expect(entries.map(choice => choice.id)).toEqual(['new','first','second']);
});

it('changes the calendar window and keeps monthly recurrence on the chosen day', () => {
  const month = calendarRange('2026-01-31','month');
  expect([month.start, month.end, month.days.length]).toEqual(['2025-12-29','2026-02-02',35]);
  expect(moveCalendar('2026-01-31','month',1)).toBe('2026-02-28');
  expect(moveCalendar('2026-12-31','month',1)).toBe('2027-01-31');
  const cycle = {repeat:'monthly' as const, day:'2026-01-31', skipped:['2026-03-31'], until:'2026-05-31'};
  expect(['2026-02-28','2026-03-31','2026-05-31','2026-07-31'].map(day=>occursOn(cycle,day)))
    .toEqual([false,false,true,false]);
});
