import { expect, it, vi } from 'vitest';
import { horizon, lanes, openSlots, taskRows } from './Planner';

it('uses calendar dates across year boundaries and preserves midnight deadlines', () => {
  const day = '2026-12-30';
  expect(['','2026-12-29',day,'2027-01-06','2027-01-07'].map(d => horizon(d,day)))
    .toEqual(['Sin fecha','Vencidas','Ese día','Próximos 7 días','Más adelante']);
  expect(taskRows({id:'5',title:'Curso',plannedTimeMinutes:'0'})[0].time).toBe('00:00');
});

it('shares width only when blocks overlap and reuses a released lane', () => {
  const result = lanes([{start:50,minutes:30},{start:0,minutes:20},{start:10,minutes:40},{start:20,minutes:10}]);
  expect(result.map(x => [x.lane,x.count])).toEqual([[0,2],[1,2],[0,2],[0,1]]);
});

vi.mock('./firebase', () => ({ database: null }));

it('keeps the same step identity when completion changes and distinguishes identical names', () => {
  const task = { id: '24', title: 'Presentación', subtasksJson: 'Revisar\u001ffalse\u001eRevisar\u001ftrue' };
  const rows = taskRows(task);
  expect(rows.map(r => r.id)).toEqual(['24','24_0','24_1']);
  expect(rows[2].done).toBe(true);
  expect(taskRows({...task, subtasksJson: task.subtasksJson.replace('false','true')})[1].id).toBe('24_0');
});

it('subtracts the union of occupied times and clips commitments to the workday', () => {
  expect(openSlots([{start:540,minutes:60},{start:450,minutes:50},{start:570,minutes:40},
    {start:1080,minutes:50}],480,1080)).toEqual(['08:20–09:00','10:10–18:00']);
});
