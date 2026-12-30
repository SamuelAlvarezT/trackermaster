import { describe, expect, it } from 'vitest';
import { scheduledPeriods } from '../../agent/scheduled-periods';
describe('recent scheduled report periods',()=>{
  it('does not backfill closed periods from before activation',()=>{
    expect(scheduledPeriods(new Date('2026-12-26T23:00:00Z'),'2026-12-26')).toEqual([]);
    const due=scheduledPeriods(new Date('2026-12-27T13:00:00Z'),'2026-12-26');
    expect(due.map(p=>[p.cadence,p.end])).toEqual([['daily','2026-12-26']]);
  });
  it('includes provisional Sunday and final closed week, and monthly when closed',()=>{
    const sunday=scheduledPeriods(new Date('2026-12-28T01:00:00Z'),'2026-12-26');
    expect(sunday.find(p=>p.cadence==='weekly')).toMatchObject({end:'2026-12-27',cutoff:'2026-12-26',provisional:true});
    const monday=scheduledPeriods(new Date('2026-12-28T13:00:00Z'),'2026-12-26');
    expect(monday.find(p=>p.cadence==='weekly')).toMatchObject({end:'2026-12-27',provisional:false});
    const january=scheduledPeriods(new Date('2027-01-01T13:00:00Z'),'2026-12-26');
    expect(january.find(p=>p.cadence==='monthly')).toMatchObject({end:'2026-12-31',provisional:false});
  });
  it('limits recovery to seven daily reports and two per longer cadence',()=>{
    const due=scheduledPeriods(new Date('2027-06-15T13:00:00Z'),'2026-12-26');
    for(const [cadence,n] of [['daily',7],['weekly',2],['monthly',2]] as const)expect(due.filter(p=>p.cadence===cadence)).toHaveLength(n);
    expect(()=>scheduledPeriods(new Date('2026-12-26T23:00:00Z'),'2026-02-31')).toThrow();
  });
});
