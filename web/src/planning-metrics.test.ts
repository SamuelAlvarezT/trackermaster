import { describe, expect, it } from 'vitest';
import { closedMetrics, focusTotals, planningAdvice, readLinkedFocus } from './planning-metrics';

describe('planning metrics', () => {
  it('compares effective time against one estimate and reservation per activity and day', () => {
    const raw = { activityKey:'1_sstep',activityTitle:'Ensayo',agendaDay:'2026-12-30',actualDurationMs:'300000',
      activityEstimate:'30',activityReserved:'25',startedAtEpoch:'1000',completedAtEpoch:'301000' };
    expect(readLinkedFocus({id:'active',data:{...raw,completedAtEpoch:null}})).toBeNull();
    expect(readLinkedFocus({id:'old',data:{completedAtEpoch:'301000',actualDurationMs:'300000'}})).toBeNull();
    const one = readLinkedFocus({id:'one',data:raw})!;
    const two = readLinkedFocus({id:'two',data:{...raw,startedAtEpoch:'310000',activityEstimate:15,activityReserved:0}})!;
    const later = {...two,day:'2027-01-02'};
    expect(focusTotals([two,one,later],'2026-12-28','2027-01-01')).toEqual([
      {...one,runs:2,effectiveMs:600000},
    ]);
  });

  it('excludes unavailable choices and historical closures without load measurement', () => {
    const closure = {completed:1,pending:2,unavailable:4,plannedMinutes:90,pendingMinutes:60};
    expect(closedMetrics([closure,{...closure,overloadMinutes:35}])).toEqual({completed:2,known:6,measured:1,overloaded:1});
    expect(planningAdvice({free:0,excess:35},'Ensayo',1)).toHaveLength(3);
  });
});
