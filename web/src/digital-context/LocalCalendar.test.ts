import { expect, it } from 'vitest';
import { readLocalCalendar } from './LocalCalendar';

const calendar = (lines: string[]) => ['BEGIN:VCALENDAR','VERSION:2.0',...lines,'END:VCALENDAR'].join('\r\n');

it('reads all-day recurrence, exceptions and detached cancellation without shifting the date',()=>{
  const imported = readLocalCalendar(calendar([
    'BEGIN:VEVENT','UID:holiday','DTSTART;VALUE=DATE:20261228','RRULE:FREQ=DAILY;COUNT=5',
    'EXDATE;VALUE=DATE:20261229','SUMMARY:Descanso','END:VEVENT',
    'BEGIN:VEVENT','UID:holiday','RECURRENCE-ID;VALUE=DATE:20261230','STATUS:CANCELLED','END:VEVENT',
    'BEGIN:VEVENT','UID:holiday','RECURRENCE-ID;VALUE=DATE:20261231','DTSTART;VALUE=DATE:20270102',
    'SUMMARY:Descanso movido','END:VEVENT',
  ]),'rutina.ics');
  const result=imported.inRange('2026-12-27','2027-01-04');
  expect(result.incomplete).toBe(false);
  expect(result.blocks.map(block=>[block.day,block.minutes,block.title]))
    .toEqual([['2026-12-28',1440,'Descanso'],['2027-01-01',1440,'Descanso'],['2027-01-02',1440,'Descanso movido']]);
});

it('clips local events at midnight and marks transparent events free',()=>{
  const imported = readLocalCalendar(calendar([
    'BEGIN:VEVENT','UID:late','DTSTART:20261231T233000','DTEND:20270101T003000','SUMMARY:Fin de año','END:VEVENT',
    'BEGIN:VEVENT','UID:free','DTSTART:20270101T080000','DTEND:20270101T083000','TRANSP:TRANSPARENT',
    'SUMMARY:Recordatorio','END:VEVENT',
  ]),'externo.ics');
  expect(imported.inRange('2026-12-31','2027-01-02').blocks.map(({day,start,minutes,busy})=>({day,start,minutes,busy})))
    .toEqual([{day:'2026-12-31',start:1410,minutes:30,busy:true},{day:'2027-01-01',start:0,minutes:30,busy:true},
      {day:'2027-01-01',start:480,minutes:30,busy:false}]);
});
