import { localDay, addDays, pendingPeriods } from '../src/assistant/engine.ts';

// The scheduled runner starts with recent, closed periods. Older history
// requires a separate explicit backfill; no automatic scan of entire history.
export function scheduledPeriods(now:Date, since:string) {
  if(!/^\d{4}-\d{2}-\d{2}$/.test(since)||!Number.isFinite(Date.parse(since+'T00:00Z'))||addDays(since,0)!==since||since>localDay(now))throw Error('INVALID_SCHEDULE_START');
  const count={daily:0,weekly:0,monthly:0};
  const cap={daily:7,weekly:2,monthly:2};
  return pendingPeriods(now).filter(p=>{
    if(p.end<since||count[p.cadence]>=cap[p.cadence])return false;
    count[p.cadence]++;
    return true;
  });
}
