import ICAL from 'ical.js';
import { shiftCalendarDay } from '../planning-calendar';

type IcalTime = InstanceType<typeof ICAL.Time>;
type IcalEvent = InstanceType<typeof ICAL.Event>;

export type ExternalCalendarBlock = {
  id: string; day: string; title: string; start: number; minutes: number; allDay: boolean; busy: boolean;
};

export type LocalCalendar = {
  name: string;
  eventCount: number;
  inRange(from: string, until: string): {blocks:ExternalCalendarBlock[]; incomplete:boolean};
};

const localMidnight = (day: string) => new Date(day + 'T00:00:00');
const icalDay = (date: IcalTime) =>
  [String(date.year).padStart(4,'0'),String(date.month).padStart(2,'0'),String(date.day).padStart(2,'0')].join('-');
const cancelled = (event:IcalEvent) => event.component.getFirstPropertyValue('status') === 'CANCELLED';
const occurrenceKey = (time:IcalTime) => time.isDate ? icalDay(time) : String(time.toUnixTime());

function calendarParts(id:string, event:IcalEvent, start:IcalTime, end:IcalTime, days:string[]): ExternalCalendarBlock[] {
  if (cancelled(event)) return [];
  const title = event.summary?.trim() || 'Evento externo';
  const busy = event.component.getFirstPropertyValue('transp') !== 'TRANSPARENT';
  if (start.isDate) {
    const first = icalDay(start);
    const until = icalDay(end);
    return days.filter(day=>day>=first && day<until).map(day=>
      ({id:id+'-'+day,day,title,start:0,minutes:1440,allDay:true,busy}));
  }
  const begin = +start.toJSDate();
  const finish = +end.toJSDate();
  const wallMinute = (date:Date) => date.getHours()*60+date.getMinutes()+(date.getSeconds()+date.getMilliseconds()/1000)/60;
  return days.flatMap(day => {
    const midnight = +localMidnight(day);
    const tomorrow = +localMidnight(shiftCalendarDay(day,1));
    const from = Math.max(begin,midnight);
    const until = Math.min(finish,tomorrow);
    if (from >= until) return [];
    const start = from === midnight ? 0 : Math.floor(wallMinute(new Date(from)));
    const rawEnd = until === tomorrow ? 1440 : Math.ceil(wallMinute(new Date(until)));
    // Render repeated DST clock hours without producing a negative block.
    const end = rawEnd > start ? rawEnd : Math.min(1440,start+Math.ceil((until-from)/60_000));
    return [{id:id+'-'+day,day,title,start,minutes:end-start,allDay:false,busy}];
  });
}

export function readLocalCalendar(text:string, name:string): LocalCalendar {
  const root = new ICAL.Component(ICAL.parse(text.replace(/^\uFEFF/,'')));
  if (root.name !== 'vcalendar') throw Error('El archivo debe ser un calendario iCalendar.');
  for (const component of root.getAllSubcomponents('vtimezone')) {
    ICAL.TimezoneService.register(new ICAL.Timezone({component}));
  }
  const components = root.getAllSubcomponents('vevent');
  const known = new Set(['UTC','Etc/UTC','GMT']);
  const undefinedZone = (component:typeof root) => ['dtstart','dtend','recurrence-id'].some(field => {
    const zone = component.getFirstProperty(field)?.getParameter('tzid');
    return typeof zone === 'string' && !known.has(zone) && !ICAL.TimezoneService.has(zone);
  });
  const unsupported = components.some(undefinedZone);
  const valid = components.filter(component => {
    if (undefinedZone(component)) return false;
    if (component.hasProperty('dtstart')) return true;
    const occurrence = component.getFirstPropertyValue('recurrence-id');
    if (component.getFirstPropertyValue('status') !== 'CANCELLED' || !(occurrence instanceof ICAL.Time)) return false;
    component.addPropertyWithValue('dtstart',occurrence);
    return true;
  });
  const detached = new Map<string, typeof root[]>();
  for (const component of valid) {
    const uid = component.getFirstPropertyValue('uid');
    if (typeof uid === 'string' && component.hasProperty('recurrence-id')) {
      detached.set(uid,[...(detached.get(uid) ?? []),component]);
    }
  }
  const masters = valid.filter(component=>!component.hasProperty('recurrence-id')).map(component => {
    const uid = component.getFirstPropertyValue('uid');
    return new ICAL.Event(component,{exceptions:typeof uid === 'string' ? detached.get(uid) ?? [] : []});
  });
  const overrides = [...detached.entries()].flatMap(([uid,components])=>components.map(component=>
    ({uid,event:new ICAL.Event(component)})));
  return {
    name, eventCount: masters.length,
    inRange(from,until) {
      const days: string[] = [];
      for (let day = from; day < until; day=shiftCalendarDay(day,1)) days.push(day);
      const result = new Map<string,ExternalCalendarBlock>();
      const eventEnd = +localMidnight(shiftCalendarDay(until,1));
      let incomplete = unsupported;
      let expanded = 0;
      const include = (id:string, event:IcalEvent, start:IcalTime, end:IcalTime) => {
        for (const block of calendarParts(id,event,start,end,days)) result.set(block.id,block);
      };
      const inactive = new Set<string>();
      for (const [index,event] of masters.entries()) {
        const uid = event.uid || String(index);
        if (cancelled(event)) { inactive.add(uid); continue; }
        try {
          if (!event.isRecurring()) {
            include(uid,event,event.startDate,event.endDate);
            continue;
          }
          const iterator = event.iterator();
          for (let next = iterator.next(); next && +next.toJSDate() < eventEnd; next = iterator.next()) {
            if (++expanded > 100_000) { incomplete = true; break; }
            const instance = event.getOccurrenceDetails(next);
            include(uid+'-'+occurrenceKey(next),instance.item,instance.startDate,instance.endDate);
          }
        } catch { incomplete = true; }
      }
      for (const {uid,event} of overrides) {
        if (inactive.has(uid) || cancelled(event)) continue;
        try { include(uid+'-'+occurrenceKey(event.recurrenceId),event,event.startDate,event.endDate); }
        catch { incomplete = true; }
      }
      return {blocks:[...result.values()].sort((a,b)=>a.day.localeCompare(b.day)||a.start-b.start),incomplete};
    },
  };
}
