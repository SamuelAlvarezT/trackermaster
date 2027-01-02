import { useEffect, useMemo, useRef, useState } from 'react';
import { addDoc, collection, doc, onSnapshot, query, runTransaction, serverTimestamp, where } from 'firebase/firestore';
import { database } from './firebase';
import { today } from './model';
import { TaskPriorityPanel } from './TaskPriorityPanel';
import './planner.css';
import { impactQuadrant, readScore, quadrants, quadrantLabels, type ImpactQuadrant } from './task-impact';
import { agendaCapacity, orderedChoices, reviewChoices, type DailyPlan } from './daily-agenda';
import { choiceOutbox, type PendingChoice } from './planner-outbox';
import { PlanningOverview, useLinkedFocus } from './PlanningOverview';
import { focusTotals } from './planning-metrics';
import type { ExternalCalendarBlock, LocalCalendar } from './digital-context/LocalCalendar';
import { calendarDate as date, calendarFreeSlots, calendarOverlap, calendarRange, calendarCategories,
  moveCalendar, occursOn, repeatLabels, shiftCalendarDay as shift, viewLabels,
  type CalendarCategory, type CalendarView, type Repeat } from './planning-calendar';

type Activity = { id: string; title: string; done: boolean; due: string; time: string; revision: number;
  priority: string; project: string; area: string; estimate: number | null; impact: number | null; importance: number | null;
  taskId: string; legacyId: string; stepId?: string; prerequisites: string[] };
type Entry = { id: string; kind: 'choice' | 'block'; activity: string; day: string;
  title: string; start: number; minutes: number; revision: number; stepId?: string; localState?: PendingChoice['state'];
  category?: CalendarCategory; flexible?: boolean; seriesId?: string; occurrenceDay?: string;
  external?: boolean; externalBusy?: boolean; allDay?: boolean };
type CalendarSeries = {block:Entry; repeat:Repeat; until?:string; skipped:string[]};
type DependencyTask = Pick<Activity, 'title' | 'done' | 'prerequisites'>;
type AgendaHabit = {id:string;minutes:number|null};

function dependencyTask(task: Record<string, string>): DependencyTask {
  return {
    title: task.title, done: task.completed === '1',
    prerequisites: (task.prerequisiteIds ?? '').split(',').filter(id => /^[1-9][0-9]*$/.test(id)),
  };
}

export function taskRows(task: Record<string, string>, revision = 0): Activity[] {
  if (task.archived === '1' || task.cancelledAtEpoch != null) return [];
  const main = { ...dependencyTask(task), id: task.id, taskId: task.id, legacyId: task.id, due: task.plannedDate || '',
    time: task.plannedTimeMinutes == null ? '' : clock(Number(task.plannedTimeMinutes)), revision,
    priority: task.priority ?? '', project: task.project ?? '', area: task.area ?? '',
    estimate: effort(task.estimatedMinutes), impact: readScore(task.impact), importance: readScore(task.importance) };
  const steps = (task.subtasksJson || '').split('\u001e').flatMap((raw, index) => {
    const [title, status, , stableId, , minutes] = raw.split('\u001f');
    if (!title.trim()) return [];
    const stepId = stableId || 'legacy-' + index;
    return [{ ...main, id: task.id + '_s' + stepId, legacyId: task.id + '_' + index,
      stepId, title: task.title + ' › ' + title, done: status === 'true', estimate: effort(minutes) }];
  });
  return [main, ...steps];
}

function effort(raw?: string) {
  const minutes = Number(raw);
  return Number.isInteger(minutes) && minutes >= 1 && minutes <= 1440 ? minutes : null;
}

const pad = (x: number) => String(x).padStart(2, '0');
const clock = (x: number) => pad(Math.floor(x / 60)) + ':' + pad(x % 60);
const short = (day: string) => date(day).toLocaleDateString('es', { weekday: 'short', day: 'numeric', timeZone: 'UTC' });

function storedCalendarHours(key: string) {
  try {
    const hours: unknown = JSON.parse(localStorage.getItem(key) ?? 'null');
    if (Array.isArray(hours) && hours.length === 2 && hours.every(Number.isInteger) &&
        hours[0] >= 0 && hours[0] < hours[1] && hours[1] <= 1439) return [Number(hours[0]),Number(hours[1])];
  } catch { /* The calendar still works without persisted preferences. */ }
  return [480,1080];
}

export function openSlots(blocks: Pick<Entry, 'start' | 'minutes'>[], from: number, until: number) {
  return calendarFreeSlots(blocks,from,until).map(slot => clock(slot.start)+'–'+clock(slot.end));
}

function calendarEntry(entry: Entry, revision: number, stepId = entry.stepId) {
  return {day:entry.day, activity:entry.activity, title:entry.title.trim(), kind:entry.kind,
    start:entry.start, minutes:entry.minutes, revision, ...(stepId ? {stepId} : {}),
    ...(entry.kind === 'block' && entry.category ? {category:entry.category} : {}),
    ...(entry.kind === 'block' && entry.flexible != null ? {flexible:entry.flexible} : {})};
}

function removedChoice(entry: Pick<Entry, 'day' | 'revision'>) {
  return { kind: 'removed_choice', day: entry.day, revision: entry.revision + 1 };
}

function occurrences(series: readonly CalendarSeries[], days: readonly string[]): Entry[] {
  return days.flatMap(day => series.filter(item => occursOn({...item,day:item.block.day},day)).map(item => ({
    ...item.block, id:item.block.id+'@'+day, day, seriesId:item.block.id, occurrenceDay:day,
  })));
}

function externalEntry(block: ExternalCalendarBlock): Entry {
  return {...block,id:'external-'+block.id,kind:'block',activity:'',revision:0,external:true,externalBusy:block.busy};
}

export function horizon(due: string, day: string) {
  if (!due) return 'Sin fecha';
  if (due < day) return 'Vencidas';
  if (due === day) return 'Ese día';
  if (due <= shift(day, 7)) return 'Próximos 7 días';
  return due.slice(0, 7) === day.slice(0, 7) ? 'Resto del mes' : 'Más adelante';
}

export function dependsOn(taskId: string, target: string, tasks: ReadonlyMap<string, Pick<Activity, 'prerequisites'>>) {
  const pending = [taskId];
  const visited = new Set<string>();
  while (pending.length) {
    const id = pending.pop()!;
    if (id === target) return true;
    if (visited.has(id)) continue;
    visited.add(id);
    pending.push(...(tasks.get(id)?.prerequisites ?? []));
  }
  return false;
}

// Pack overlapping events in parallel columns, resetting at each free interval.
export function lanes<T extends {start:number; minutes:number}>(events: T[]) {
  const groups: { ends: number[]; items: {event:T; lane:number}[] }[] = [];
  for (const event of [...events].sort((a,b) => a.start-b.start)) {
    let group = groups[groups.length-1];
    if (!group || group.ends.every(end => end <= event.start)) {
      group = { ends: [], items: [] };
      groups.push(group);
    }
    const free = group.ends.findIndex(end => end <= event.start);
    const lane = free < 0 ? group.ends.length : free;
    group.ends[lane] = event.start + event.minutes;
    group.items.push({event,lane});
  }
  return groups.flatMap(g => g.items.map(item => ({...item,count:g.ends.length})));
}

export function Planner({ uid, dataset, habitNames = {}, externalCalendar }: {
  uid: string; dataset?: string; habitNames?: Record<string,string>; externalCalendar?:LocalCalendar;
}) {
  const [day, setDay] = useState(today);
  const [tasks, setTasks] = useState<Activity[]>([]);
  const [dependencyGraph, setDependencyGraph] = useState(new Map<string, DependencyTask>());
  const [entries, setEntries] = useState<Entry[]>([]);
  const [removedChoiceRevisions, setRemovedChoiceRevisions] = useState(new Map<string, number>());
  const [dailyPlan, setDailyPlan] = useState<DailyPlan | null>(null);
  const [agendaOutbox, setAgendaOutbox] = useState<PendingChoice[]>([]);
  const flushingChoice = useRef<string | null>(null);
  const [habitSnapshot, setHabitSnapshot] = useState<{day:string;items:AgendaHabit[]} | null>(null);
  const [draft, setDraft] = useState<Entry | null>(null);
  const [repeat, setRepeat] = useState<Repeat | ''>('');
  const [repeatUntil, setRepeatUntil] = useState('');
  const [confirmEnd, setConfirmEnd] = useState(false);
  const [series, setSeries] = useState<CalendarSeries[] | null>(null);
  const [preview, setPreview] = useState<{day:string;blocks:Entry[]} | null>(null);
  const [replan, setReplan] = useState<{entry: Entry; day: string} | null>(null);
  const [reviewOpen, setReviewOpen] = useState(false);
  const [balanceOpen, setBalanceOpen] = useState(false);
  const focusSessions = useLinkedFocus(uid,dataset);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [search, setSearch] = useState('');
  const [capture, setCapture] = useState('');
  const [parent, setParent] = useState<Activity | null>(null);
  const [pending, setPending] = useState<string[]>([]);
  const [conflict, setConflict] = useState(false);
  const [showDone, setShowDone] = useState(false);
  const [matrix, setMatrix] = useState<ImpactQuadrant|null>(null);
  const [filter, setFilter] = useState('Todas');
  const [category, setCategory] = useState({priority:'',project:'',area:''});
  const [collapsed, setCollapsed] = useState<string[]>([]);
  const [editTask, setEditTask] = useState<Activity | null>(null);
  const [editDependencies, setEditDependencies] = useState<Activity | null>(null);
  const [sort, setSort] = useState<'title' | 'due' | 'priority' | 'project' | 'area' | 'estimate'>('due');
  const [timeline, setTimeline] = useState(false);
  const [view, setView] = useState<CalendarView>('week');
  const hoursKey = 'trackmaster:calendar-hours:' + uid + ':' + (dataset ?? '');
  const [hours, setHours] = useState(() => storedCalendarHours(hoursKey));
  const [retry, setRetry] = useState(0);
  const visible = calendarRange(day,view);
  const fetchRange = view === 'day' ? calendarRange(day,'week') : visible;
  const from = fetchRange.start;
  const to = fetchRange.end;
  const path = 'users/' + uid + '/plans/' + dataset + '/entries';
  const dayPath = 'users/' + uid + '/plans/' + dataset + '/days/' + day;
  const seriesPath = 'users/' + uid + '/plans/' + dataset + '/calendar_series';
  const external = useMemo(()=>externalCalendar?.inRange(from,to),[externalCalendar,from,to]);
  useEffect(() => {
    if (hours[0] >= hours[1]) return;
    try { localStorage.setItem(hoursKey,JSON.stringify(hours)); } catch { /* Preference storage is optional. */ }
  }, [hours,hoursKey]);
  async function syncChoices() {
    if (!database || !dataset || flushingChoice.current || !navigator.onLine) return;
    const outbox = choiceOutbox(localStorage,uid,dataset);
    let pending: PendingChoice | undefined;
    try {
      pending = outbox.pending().find(choice => choice.state === 'pending');
      if (!pending) return;
      const choice = pending;
      flushingChoice.current = choice.id;
      const ref = doc(database,path,choice.id);
      const write = (stable: boolean) => runTransaction(database!, async tx => {
        const existing = (await tx.get(ref)).data();
        if (existing && existing.kind !== 'removed_choice') {
          return existing.kind === 'choice' && existing.activity === choice.activity &&
            existing.minutes === choice.minutes && (existing.stepId == null || existing.stepId === choice.stepId);
        }
        const revision = existing?.revision ?? 0;
        if (revision !== (choice.baseRevision ?? 0)) return false;
        tx.set(ref, {activity:choice.activity,day:choice.day,title:'',kind:'choice',start:-1,
          minutes:choice.minutes,revision:revision+1,...(stable && choice.stepId ? {stepId:choice.stepId} : {})});
        return true;
      });
      let applied;
      try { applied = await write(true); }
      catch (failure) {
        if (!choice.stepId || (failure as {code?:string})?.code !== 'permission-denied') throw failure;
        applied = await write(false);
      }
      outbox.finish(choice,!applied);
      setAgendaOutbox(outbox.pending());
    } catch (failure) {
      if (pending && (failure as {code?:string})?.code === 'permission-denied') {
        outbox.finish(pending,true);
        setAgendaOutbox(outbox.pending());
      }
    } finally { flushingChoice.current = null; }
  }
  useEffect(() => {
    setAgendaOutbox([]);
    if (!dataset) return;
    const outbox = choiceOutbox(localStorage,uid,dataset);
    try { setAgendaOutbox(outbox.pending()); }
    catch { setError('No se pudieron leer las elecciones guardadas en este navegador.'); }
    const sync = () => { void syncChoices(); };
    const read = (event: StorageEvent) => {
      if (event.key?.startsWith(outbox.prefix)) {
        try { setAgendaOutbox(outbox.pending()); }
        catch { setError('No se pudieron leer las elecciones guardadas en este navegador.'); }
      }
    };
    sync();
    window.addEventListener('online',sync);
    window.addEventListener('storage',read);
    const interval = window.setInterval(sync,4_000);
    return () => {
      window.clearInterval(interval);
      window.removeEventListener('online',sync);
      window.removeEventListener('storage',read);
    };
  }, [dataset,uid,path]);
  useEffect(() => {
    if (!database || !dataset) return;
    const fail = () => setError('No se pudo cargar la lista de tareas. Comprueba tu conexión y los permisos.');
    return onSnapshot(query(collection(database, 'users', uid, 'datasets', dataset, 'tasks'), where('deleted', '==', false)),
      result => {
        const rows = result.docs.map(row => row.data());
        setTasks(rows.flatMap(row => taskRows(row.data, row.revision)));
        setDependencyGraph(new Map(rows.map(row => [row.data.id, dependencyTask(row.data)])));
      }, fail);
  }, [uid, dataset, retry]);
  const inbox = 'users/' + uid + '/plans/' + dataset + '/requests';
  useEffect(() => {
    if (!database || !dataset) return;
    return onSnapshot(query(collection(database, inbox), where('status', 'in', ['queued', 'conflict'])), result => {
      setPending(result.docs.filter(row => row.data().status === 'queued').map(row => row.data().activity as string));
      if (result.docChanges().some(change => change.type !== 'removed' && change.doc.data().status === 'conflict')) {
        setConflict(true);
      }
    }, () => setError('No se pudieron consultar los cambios pendientes.'));
  }, [inbox, dataset, retry]);
  async function request(action: 'create' | 'step' | 'complete' | 'reopen' | 'edit', task?: Activity, title = '') {
    if (!database || busy) return;
    setBusy(true);
    try {
      const stableCompletion = task?.stepId && (action === 'complete' || action === 'reopen');
      const command = stableCompletion ? 'edit' : action;
      await addDoc(collection(database, inbox), {
        action: command, title: stableCompletion ? JSON.stringify({stepId: task.stepId, completed: action === 'complete'}) : title.trim(),
        activity: (command === 'edit' ? task?.taskId : task?.legacyId) ?? '', revision: task?.revision ?? 0,
        created: serverTimestamp(), status: 'queued',
      });
      if (action === 'edit') { setEditTask(null); setEditDependencies(null); }
      else if (title) { setCapture(''); setParent(null); }
    } catch {
      setError('No se pudo enviar el cambio a Android.');
    } finally { setBusy(false); }
  }
  useEffect(() => {
    if (!database || !dataset) return;
    setEntries([]);
    setRemovedChoiceRevisions(new Map());
    return onSnapshot(query(collection(database, path), where('day', '>=', from), where('day', '<', to)),
      result => {
        const visibleEntries: Entry[] = [];
        const removedRevisions = new Map<string, number>();
        for (const row of result.docs) {
          const data = row.data();
          if (data.kind === 'removed_choice') removedRevisions.set(row.id, data.revision);
          else visibleEntries.push({ ...data, id: row.id } as Entry);
        }
        setEntries(visibleEntries);
        setRemovedChoiceRevisions(removedRevisions);
      },
      () => setError('Agenda no disponible. Comprueba la conexión y las reglas de Firebase.'));
  }, [path, from, to, dataset, retry]);
  useEffect(() => {
    setSeries(null);
    if (!database || !dataset) return;
    return onSnapshot(collection(database,seriesPath), result => {
      const records: CalendarSeries[] = result.docs.flatMap(row => {
        const {repeat, until, skipped, ...fields} = row.data();
        if (typeof repeat !== 'string' || !(repeat in repeatLabels)) return [];
        return [{block:{...fields,id:row.id,kind:'block'} as Entry,
          repeat:repeat as Repeat,until:until ?? undefined,skipped:Array.isArray(skipped)?skipped:[]}];
      });
      setSeries(records);
    }, () => setSeries(null));
  }, [seriesPath,dataset,retry]);
  const draftDay = draft?.kind === 'block' ? draft.day : '';
  const outsideRange = !!draftDay && (draftDay < from || draftDay >= to);
  const externalPreview = useMemo(()=>outsideRange && externalCalendar
    ? externalCalendar.inRange(draftDay,shift(draftDay,1)).blocks.map(externalEntry) : [],
  [externalCalendar,draftDay,outsideRange]);
  useEffect(() => {
    setPreview(null);
    if (!database || !dataset || !draftDay || (draftDay >= from && draftDay < to)) return;
    return onSnapshot(query(collection(database,path),where('day','==',draftDay)), result => {
      if (result.metadata?.fromCache) return;
      setPreview({day:draftDay,blocks:result.docs.map(row=>({...row.data(),id:row.id} as Entry))
        .filter(entry=>entry.kind==='block')});
    }, () => setPreview(null));
  }, [dataset,draftDay,from,to,path]);
  useEffect(() => {
    setDailyPlan(null);
    if (!database || !dataset) return;
    return onSnapshot(doc(database, dayPath), result => {
      const data = result.data();
      setDailyPlan({day, order: data?.order ?? [], important: data?.important ?? [],
        revision: data?.revision ?? 0, review: data?.review ?? null});
    }, () => setDailyPlan(null));
  }, [day, dayPath, dataset, retry]);
  useEffect(() => {
    setHabitSnapshot(null);
    if (!database || !dataset || day !== today()) return;
    const reference = doc(database,'users',uid,'datasets',dataset,'agenda_habits',day);
    return onSnapshot(reference, result => {
      const values = result.data()?.items;
      if (!Array.isArray(values)) return;
      const habits = new Map<string, AgendaHabit>();
      for (const item of values) {
        if (typeof item?.id !== 'string' || !/^[1-9][0-9]*$/.test(item.id) || habits.has(item.id)) continue;
        const minutes = typeof item.minutes === 'number' && Number.isInteger(item.minutes)
          && item.minutes >= 0 && item.minutes <= 1440 ? item.minutes : null;
        habits.set(item.id,{id:item.id,minutes});
      }
      setHabitSnapshot({day,items:[...habits.values()]});
    }, () => setHabitSnapshot(null));
  }, [day, dataset, uid, retry]);
  if (!dataset) return <section className="planner"><h1>Agenda</h1><p>Completa el primer envío desde Ajustes de Android para planificar con tus tareas.</p></section>;
  const lookup = new Map(tasks.flatMap(t => [[t.id, t], [t.legacyId, t]]));
  const roots = tasks.filter(t => !t.stepId);
  const dependenciesPending = (t: Activity) => t.prerequisites.filter(id => dependencyGraph.get(id)?.done !== true);
  const hasPendingEdit = (t: Activity) => pending.some(id => id.split('_')[0] === t.taskId);
  const resolve = (e: Pick<Entry, 'activity' | 'stepId'>) => lookup.get(
    e.stepId ? e.activity.split('_')[0] + '_s' + e.stepId : e.activity,
  );
  const label = (e: Entry) => e.title || resolve(e)?.title || 'Actividad no disponible';
  const currentDailyPlan = dailyPlan?.day === day ? dailyPlan : null;
  const closed = Boolean(currentDailyPlan?.review);
  const choicesForDay = new Map(entries.filter(e => e.day === day && e.kind === 'choice').map(e => [e.id,e]));
  for (const queued of agendaOutbox.filter(choice => choice.day === day)) {
    const original = choicesForDay.get(queued.id);
    if (!original) choicesForDay.set(queued.id,{...queued,revision:0,title:'',start:-1,kind:'choice',localState:queued.state});
    else if (queued.state === 'conflict') choicesForDay.set(queued.id,{...original,localState:'conflict'});
  }
  const choices = orderedChoices([...choicesForDay.values()], currentDailyPlan?.order ?? []);
  const blocks = [...entries.filter(e => e.kind === 'block'),...occurrences(series ?? [],fetchRange.days),
    ...(external?.blocks ?? []).map(externalEntry)]
    .sort((a,b) => a.start - b.start || a.id.localeCompare(b.id));
  const dayBlocks = blocks.filter(block => block.day === day);
  const busyDayBlocks = dayBlocks.filter(block=>block.externalBusy!==false);
  const choiceIds = choices.map(choice => choice.id);
  const important = (currentDailyPlan?.important ?? []).filter(id => choiceIds.includes(id));
  const review = currentDailyPlan?.review ?? reviewChoices(choices.map(choice => ({...choice, done:resolve(choice)?.done})));
  const activityId = (entry: Entry) => resolve(entry)?.id ?? entry.activity;
  const habits = habitSnapshot?.day === day ? habitSnapshot.items : [];
  const habitMinutes = habits.flatMap(habit => habit.minutes == null ? [] :
    [{activity:'habit-' + habit.id,minutes:habit.minutes}]);
  const capacity = agendaCapacity(
    [...choices.filter(choice => resolve(choice)?.done !== true).map(choice => ({...choice, activity: activityId(choice)})),...habitMinutes],
    busyDayBlocks.map(block => ({...block, activity: activityId(block)})),
    [hours[0], hours[1]],
  );
  const dayFocus = new Map(focusTotals(focusSessions ?? [],day,shift(day,1)).map(total => [total.key,total]));
  const priorityActivity = choices.map(choice => ({ choice, task:resolve(choice) })).filter(row => row.task?.done === false);
  const recommended = (priorityActivity.find(row => important.includes(row.choice.id)) ??
    priorityActivity.find(row => (row.task?.impact ?? 0) >= 4))?.task?.title;
  const remaining = choices.filter(e => resolve(e)?.done === false).reduce((sum,e) => sum + e.minutes, 0);
  const slots = openSlots(busyDayBlocks,hours[0],hours[1]);
  const chosenIds = new Set(choices.map(choice => resolve(choice)?.id ?? choice.activity));
  const matrixTasks = roots.filter(t => !t.done);
  const matching = tasks.filter(t => t.done === showDone
    && (matrix === null || impactQuadrant(t.impact, lookup.get(t.taskId)?.estimate ?? null) === matrix)
    && [t.title,t.project,t.area,t.priority,String(t.estimate ?? '')].some(s => s.toLowerCase().includes(search.trim().toLowerCase()))
    && (Object.keys(category) as (keyof typeof category)[]).every(field => !category[field] || t[field] === category[field])
    && (filter === 'Todas' || horizon(t.due,day) === filter));
  const rank = (p: string) => ['Alta','Media','Baja',''].indexOf(p);
  function compare(a: Activity,b: Activity) {
    if (sort === 'estimate') return (a.estimate ?? Infinity) - (b.estimate ?? Infinity);
    if (sort === 'priority') return rank(a.priority) - rank(b.priority);
    if (sort === 'due') return (a.due || '9999').localeCompare(b.due || '9999');
    return a[sort].localeCompare(b[sort], 'es');
  }
  const groups = new Map<string,Activity[]>();
  for (const task of matching) {
    const key = task.taskId;
    groups.set(key,[...(groups.get(key) ?? []),task]);
  }
  const visibleTasks = [...groups].sort(([a],[b]) => compare(lookup.get(a)!,lookup.get(b)!))
    .flatMap(([id,group]) => !group.some(row => row.id === id) || !collapsed.includes(id) ? group : group.filter(row => row.id === id));
  const hourlyBlocks = view === 'day' ? dayBlocks : blocks;
  const firstHour = Math.floor(Math.min(...hours,...hourlyBlocks.map(b => b.start))/60);
  const lastHour = Math.ceil(Math.max(...hours,...hourlyBlocks.map(b => b.start+b.minutes))/60);
  const ticks = Array.from({length:Math.max(1,lastHour-firstHour)},(_,i) => (firstHour+i)*60);
  function create(kind: Entry['kind'], activity = '', minutes = 30, targetDay = day, start = 540) {
    const selected = lookup.get(activity);
    activity = selected?.legacyId ?? activity;
    openDraft({ id: kind === 'choice' ? targetDay + '_' + activity : crypto.randomUUID(), kind, activity,
      title: '', day: targetDay, start: kind === 'choice' ? -1 : start, minutes, revision: 0, stepId: selected?.stepId });
  }
  function openDraft(entry: Entry, definition?: CalendarSeries) {
    setError('');
    setRepeat(definition?.repeat ?? '');
    setRepeatUntil(definition?.until ?? '');
    setConfirmEnd(false);
    setDraft(entry);
  }
  const editingSeries = draft?.seriesId ? series?.find(item=>item.block.id===draft.seriesId) : undefined;
  const previewAvailable = !draftDay || (draftDay >= from && draftDay < to) || preview?.day === draftDay;
  const editBlocks = !draftDay ? [] : (draftDay >= from && draftDay < to ? blocks.filter(block=>block.day===draftDay)
    : [...(preview?.day===draftDay ? preview.blocks : []),...occurrences(series??[],[draftDay]),...externalPreview])
    .filter(block => block.externalBusy !== false && block.id !== draft?.id &&
      !(editingSeries && !draft?.occurrenceDay && block.seriesId === editingSeries.block.id));
  const draftSlot = draft && draft.kind === 'block' && draft.minutes > 0 ?
    calendarFreeSlots(editBlocks,hours[0],hours[1]).find(slot=>slot.end-slot.start>=draft.minutes) : undefined;
  async function saveCalendar(entry: Entry, action: 'save' | 'skip' | 'end' = 'save') {
    if (!database || busy) return;
    if (!entry.seriesId && !repeat && action === 'save') {
      await save(entry);
      return;
    }
    setBusy(true);
    setError('');
    try {
      const definition = entry.seriesId ? series?.find(item=>item.block.id===entry.seriesId) : undefined;
      if (entry.seriesId && !definition) throw Error('conflict');
      const ref = doc(database,seriesPath,definition?.block.id ?? entry.id);
      await runTransaction(database,async tx => {
        const previous = (await tx.get(ref)).data();
        const revision = previous?.revision ?? 0;
        if (revision !== (definition?.block.revision ?? 0)) throw Error('conflict');
        if (entry.occurrenceDay && definition) {
          const original = entry.occurrenceDay;
          if (!occursOn({...definition,day:definition.block.day},original)) throw Error('conflict');
          if (action === 'end') {
            if (original <= definition.block.day) tx.delete(ref);
            else tx.set(ref,{...previous,revision:revision+1,until:shift(original,-1)});
            return;
          }
          if (action !== 'skip') {
            const override = doc(database!,path,'occ-'+definition.block.id+'-'+original);
            if ((await tx.get(override)).data()) throw Error('conflict');
            tx.set(override,calendarEntry(entry,1,previous?.stepId ?? entry.stepId));
          }
          tx.set(ref,{...previous,revision:revision+1,skipped:[...new Set([...definition.skipped,original])].sort()});
          return;
        }
        const ordinary = !definition && entry.revision > 0 ? doc(database!,path,entry.id) : null;
        if (ordinary && (await tx.get(ordinary)).data()?.revision !== entry.revision) throw Error('conflict');
        tx.set(ref,{...calendarEntry(entry,revision+1,previous?.stepId ?? entry.stepId),
          repeat,until:repeatUntil || null,skipped:definition?.skipped ?? []});
        if (ordinary) tx.delete(ordinary);
      });
      setDraft(null);
      if (action === 'save') setDay(entry.day);
    } catch {
      setError('No se guardó el bloque. Comprueba la conexión y vuelve a abrir su versión actual.');
    } finally { setBusy(false); }
  }
  async function save(entry: Entry, remove = false) {
    if (!database || busy) return;
    setBusy(true);
    try {
      const {id, stepId} = entry;
      if (entry.kind === 'choice' && !remove && entry.revision === 0) {
        const outbox = choiceOutbox(localStorage,uid,dataset!);
        outbox.add({id,day:entry.day,activity:entry.activity,minutes:entry.minutes,stepId,
          baseRevision:removedChoiceRevisions.get(id) ?? 0});
        setAgendaOutbox(outbox.pending());
        setDraft(null);
        setDay(entry.day);
        setError('');
        void syncChoices();
        return;
      }
      const ref = doc(database, path, id);
      const configuredStep = stepId ?? resolve(entry)?.stepId;
      const canShare = configuredStep && /^[A-Za-z0-9-]{1,48}$/.test(configuredStep);
      const write = (includeStep: boolean) => runTransaction(database!, async tx => {
        const previous = await tx.get(ref);
        const stored = previous.data();
        if ((stored?.revision ?? 0) !== entry.revision || (stored && stored.kind !== entry.kind)) throw Error('conflict');
        if (remove && entry.kind === 'choice') tx.set(ref, removedChoice(entry));
        else if (remove) tx.delete(ref);
        else {
          const stable = previous.data()?.stepId ?? (includeStep && canShare ? configuredStep : undefined);
          const block = {...entry,category:entry.category ?? previous.data()?.category,
            flexible:entry.flexible ?? previous.data()?.flexible};
          tx.set(ref,calendarEntry(block,entry.revision+1,stable));
        }
      });
      try { await write(true); }
      catch (failure) {
        if (!canShare || remove || (failure as {code?: string})?.code !== 'permission-denied') throw failure;
        await write(false);
      }
      setDraft(null);
      if (!remove) setDay(entry.day);
      setError('');
    } catch (failure) {
      setError(failure instanceof Error && failure.message === 'conflict'
        ? 'La actividad cambió en otro dispositivo. Vuelve a abrirla para editar su última versión.'
        : 'No se guardó el cambio. Comprueba la conexión y los permisos de tu cuenta.');
    } finally { setBusy(false); }
  }
  function discardLocalChoice(entry: Entry) {
    if (flushingChoice.current === entry.id) {
      setError('La elección se está sincronizando. Vuelve a comprobarla en un momento.');
      return;
    }
    const outbox = choiceOutbox(localStorage,uid,dataset!);
    try {
      outbox.discard(entry.id);
      setAgendaOutbox(outbox.pending());
    } catch { setError('No se pudo quitar la copia guardada en el navegador.'); }
  }
  async function saveDailyPlan(order: string[], marked: string[]) {
    if (!database || busy || !currentDailyPlan || closed) return;
    setBusy(true);
    setError('');
    try {
      const reference = doc(database, dayPath);
      await runTransaction(database, async tx => {
        const previous = await tx.get(reference);
        if ((previous.data()?.revision ?? 0) !== currentDailyPlan.revision) throw Error('conflict');
        tx.set(reference, {day, order, important: marked, revision: currentDailyPlan.revision + 1});
      });
    } catch {
      setError('No se guardó el orden o la importancia del día. Revisa la agenda actualizada.');
    } finally { setBusy(false); }
  }
  function moveChoice(from: number, to: number) {
    const order = [...choiceIds];
    [order[from], order[to]] = [order[to], order[from]];
    void saveDailyPlan(order, important);
  }
  async function saveReview() {
    if (!database || busy || !currentDailyPlan) return;
    setBusy(true);
    setError('');
    try {
      const reference = doc(database, dayPath);
      await runTransaction(database, async tx => {
        const previous = await tx.get(reference);
        const data = previous.data();
        if ((data?.revision ?? 0) !== currentDailyPlan.revision) throw Error('conflict');
        if (!closed) {
          const records = await Promise.all(choices.map(choice => tx.get(doc(database!, path, choice.id))));
          if (records.some((record,index) => record.data()?.kind !== 'choice' || record.data()?.revision !== choices[index].revision)) throw Error('conflict');
        }
        tx.set(reference, { day, order:data?.order ?? [], important:data?.important ?? [],
          revision:currentDailyPlan.revision+1, review:closed ? null : {...review,closedAt:serverTimestamp(),
            ...(capacity ? {overloadMinutes:capacity.excess} : {})} });
      });
      setReviewOpen(false);
    } catch {
      setError('No se pudo guardar la revisión. Revisa la agenda actualizada.');
    } finally { setBusy(false); }
  }
  async function rescheduleChoice(entry: Entry, targetDay: string) {
    if (!database || busy || !targetDay || targetDay === entry.day) return;
    setBusy(true);
    setError('');
    try {
      const source = doc(database, path, entry.id);
      const targetId = targetDay + '_' + entry.activity;
      const target = doc(database, path, targetId);
      const sourceDay = doc(database, dayPath);
      const destinationDay = doc(database, 'users', uid, 'plans', dataset!, 'days', targetDay);
      const event = doc(database, 'users', uid, 'plans', dataset!, 'reschedules', crypto.randomUUID());
      await runTransaction(database, async tx => {
        const [current, destination, oldSettings, newSettings] = await Promise.all([
          tx.get(source),tx.get(target),tx.get(sourceDay),tx.get(destinationDay),
        ]);
        if (current.data()?.revision !== entry.revision || current.data()?.kind !== 'choice') throw Error('conflict');
        if (destination.exists() && destination.data()?.kind !== 'removed_choice') throw Error('duplicate');
        const oldDay = oldSettings.data();
        const newDay = newSettings.data();
        if (oldDay?.review || newDay?.review) throw Error('closed');
        const stepId = current.data()?.stepId ?? resolve(entry)?.stepId;
        tx.set(target, {day:targetDay, activity:entry.activity, title:'', kind:'choice',
          start:-1, minutes:entry.minutes, revision:(destination.data()?.revision ?? 0)+1, ...(stepId ? {stepId} : {})});
        tx.set(source, removedChoice(entry));
        tx.set(event,{day:entry.day,destination:targetDay,activity:entry.activity,createdAt:serverTimestamp()});
        const order: string[] = oldDay?.order ?? [];
        const marked: string[] = oldDay?.important ?? [];
        if (order.includes(entry.id) || marked.includes(entry.id)) {
          tx.set(sourceDay,{day:entry.day,order:order.filter(id=>id!==entry.id),
            important:marked.filter(id=>id!==entry.id),revision:oldDay!.revision+1});
        }
        if (marked.includes(entry.id)) {
          const nextMarked = [...new Set([...(newDay?.important ?? []),targetId])];
          tx.set(destinationDay,{day:targetDay,order:newDay?.order ?? [],
            important:nextMarked,revision:(newDay?.revision ?? 0)+1});
        }
      });
      setReplan(null);
      setDay(targetDay);
    } catch (failure) {
      const reason = failure instanceof Error ? failure.message : '';
      setError(reason === 'duplicate' ? 'Esta actividad ya está elegida para ese día.'
        : reason === 'closed' ? 'Reabre la agenda del día para mover la elección.'
        : 'No se pudo reprogramar. Comprueba la conexión y la versión de la elección.');
    } finally { setBusy(false); }
  }
  const replanDue = replan ? resolve(replan.entry)?.due : null;
  const replanCapacity = replan && fetchRange.days.includes(replan.day) ? agendaCapacity([
    ...entries.filter(entry => entry.day === replan.day && entry.kind === 'choice' && resolve(entry)?.done !== true)
      .map(entry => ({...entry,activity:activityId(entry)})),
    {activity:activityId(replan.entry),minutes:replan.entry.minutes},
  ], blocks.filter(block => block.day === replan.day && block.externalBusy !== false).map(block => ({...block,activity:activityId(block)})),
  [hours[0],hours[1]]) : null;
  return <section className="planner">
    <header><h1>Agenda</h1><button onClick={() => setDay(today())}>Hoy</button>
      <button aria-label={viewLabels[view]+' anterior'} onClick={() => setDay(moveCalendar(day,view,-1))}>‹</button>
      <input aria-label="Día seleccionado" type="date" value={day} onChange={e => e.target.value && setDay(e.target.value)}/>
      <button aria-label={viewLabels[view]+' siguiente'} onClick={() => setDay(moveCalendar(day,view,1))}>›</button>
      <div role="group" aria-label="Vistas del calendario">{(Object.keys(viewLabels) as CalendarView[]).map(mode =>
        <button key={mode} aria-pressed={view===mode} onClick={()=>setView(mode)}>{viewLabels[mode]}</button>)}</div>
      {view !== 'month' && <button aria-pressed={timeline} onClick={() => setTimeline(!timeline)}>{timeline ? 'Vista compacta' : 'Vista por horas'}</button>}
      <button aria-expanded={balanceOpen} onClick={() => setBalanceOpen(!balanceOpen)}>Balance</button>
      <button className="primary" onClick={() => create('block')}>+ Compromiso</button></header>
    {error && !draft && !replan && !reviewOpen && <p role="alert">{error} <button onClick={() => {setError(''); setRetry(retry+1);}}>Reintentar</button></p>}
    {external?.incomplete && <p role="status">Algunos eventos externos tienen zonas horarias sin definir o demasiadas repeticiones.</p>}
    {balanceOpen && <PlanningOverview key={calendarRange(day,'week').start} uid={uid} dataset={dataset} day={day}
      sessions={focusSessions} capacity={capacity ?? undefined} priority={recommended}/>}
    {view === 'month' ? <section className="calendar-month" aria-label="Calendario mensual">
      <h2>{date(day).toLocaleDateString('es',{month:'long',year:'numeric',timeZone:'UTC'})}</h2>
      <div className="calendar-grid">
        {['Lun','Mar','Mié','Jue','Vie','Sáb','Dom'].map(label=><div key={label} className="calendar-weekday">{label}</div>)}
        {visible.days.map(d => {
          const count = blocks.filter(block=>block.day===d).length;
          return <button key={d} type="button" aria-label={d+(count ? ' · '+count+' bloques' : '')}
            aria-pressed={d===day} className={d.slice(0,7)!==day.slice(0,7)?'outside-month':''} onClick={()=>setDay(d)}>
            <span>{Number(d.slice(-2))}</span>{count > 0 && <small>{count}</small>}
          </button>;
        })}
      </div>
      <div className="calendar-month-detail">
        {dayBlocks.map(block => <button key={block.id} disabled={block.external} onClick={()=>openDraft(block)}>
          {block.allDay ? 'Todo el día' : clock(block.start)+'–'+clock(block.start+block.minutes)} · {label(block)}
          {block.external && ' · Externo'}
        </button>)}
        <button aria-label={'Añadir compromiso '+day} onClick={()=>create('block','',30,day)}>+ Compromiso</button>
      </div>
    </section> : timeline ? <div className={'agenda-week hourly'+(view==='day'?' calendar-day':'')}>
      <div><div className="tick-head">Hora</div>{ticks.map(t => <div key={t} className="tick">{clock(t)}</div>)}</div>
      {visible.days.map(d => <div key={d} className={d === day ? 'chosen' : ''}>
        <button className="day-label" onClick={() => setDay(d)}>{short(d)}</button>
        <div className="time-track" onDragOver={e => {
          if (e.dataTransfer.types.includes('application/x-trackmaster-block')) e.preventDefault();
        }} onDrop={e => {
          const id = e.dataTransfer.getData('application/x-trackmaster-block');
          const block = blocks.find(b => b.id === id);
          if (!block || block.external) return;
          e.preventDefault();
          const offset = Math.max(0,e.clientY-e.currentTarget.getBoundingClientRect().top);
          const start = Math.min(1440-block.minutes,firstHour*60+Math.floor(offset/15)*15);
          openDraft({...block,day:d,start});
        }}>
          {ticks.map(t => <button key={t} aria-label={'Nuevo compromiso '+d+' '+clock(t)}
            onClick={() => create('block','',30,d,t)}>+</button>)}
          {lanes(blocks.filter(b => b.day === d)).map(({event:b,lane,count}) => {
            const range = b.allDay ? 'Todo el día' : clock(b.start)+'–'+clock(b.start+b.minutes);
            return <button key={b.id} className={b.external ? 'calendar-external' : b.activity ? 'reservation' : 'appointment'}
              title={range+' · '+label(b)} onClick={() => openDraft(b)} disabled={b.external} draggable={!b.external}
              onDragStart={e => {
                e.dataTransfer.setData('application/x-trackmaster-block',b.id);
                e.dataTransfer.effectAllowed='move';
              }}
              style={{top:b.start-firstHour*60,height:Math.max(3,b.minutes),left:lane*100/count+'%',width:100/count+'%'}}>
              <b>{range}</b>{label(b)}</button>;
          })}
        </div>
      </div>)}
    </div> : <div className={'agenda-week'+(view==='day'?' calendar-day':'')}>{visible.days.map(d => <article key={d} className={d === day ? 'chosen' : ''}>
      <button className="day-label" onClick={() => setDay(d)}>{short(d)}</button>
      {blocks.filter(b => b.day === d).map(b => <button key={b.id} disabled={b.external}
        className={b.external ? 'calendar-external' : b.activity ? 'reservation' : 'appointment'}
        onClick={() => openDraft(b)}><b>{b.allDay ? 'Todo el día' : clock(b.start)+'–'+clock(b.start+b.minutes)}</b>{label(b)}
        {b.external && <small className="calendar-block-kind">Calendario externo</small>}
        {(b.seriesId || b.category || b.flexible != null) && <small className="calendar-block-kind">
          {[b.seriesId ? 'Recurrente' : '', b.category ? calendarCategories[b.category] : '', (b.flexible ?? !!b.activity) ? 'Flexible' : 'Fijo'].filter(Boolean).join(' · ')}
        </small>}</button>)}
      <button aria-label={'Añadir compromiso ' + d} onClick={() => create('block','',30,d)}>+</button>
    </article>)}</div>}
    <div className="free-time"><strong>Tiempo libre · {short(day)}</strong>
      {hours.map((value,index) => <input key={index} type="time" aria-label={index ? 'Fin de jornada' : 'Inicio de jornada'}
        value={clock(value)} onChange={e => {
          if (!e.target.value) return;
          const next = [...hours];
          next[index] = e.target.valueAsNumber / 60000;
          setHours(next);
        }}/>)}
      <span>{hours[0] >= hours[1] ? 'El final debe ser posterior al inicio.' : slots.join(' · ') || 'Jornada ocupada'}</span>
    </div>
    {!closed && <TaskPriorityPanel tasks={roots.filter(t=>!hasPendingEdit(t) && !dependenciesPending(t).length)} day={day}
      blocks={busyDayBlocks.map(block => ({...block,activity:activityId(block)}))}
      choices={[...choices.map(choice => ({...choice,activity:activityId(choice),minutes:resolve(choice)?.done ? 0 : choice.minutes})),...habitMinutes]}
      hours={[hours[0],hours[1]]} onChoose={(t,minutes)=>create('choice',t.id,minutes)}/>}
    <div className="plan-columns"><section><h2>{day === today() ? 'Hoy' : short(day)} · {remaining} min pendientes</h2>
      {capacity && <p>{capacity.occupied} min ocupados · {capacity.unreserved} min sin reservar · {capacity.excess > 0
        ? <strong className="late">Sobrecarga de {capacity.excess} min</strong> : capacity.free + ' min disponibles'}</p>}
      {!!important.length && <p>{important.length} importantes para este día</p>}
      {!!habits.length && <div>
        <h3>Hábitos pendientes</h3>
        <ul>{habits.map(habit => <li key={habit.id}>{habitNames[habit.id] ?? 'Hábito pendiente'}
          {habit.minutes == null ? '' : ' · ' + habit.minutes + ' min'}</li>)}</ul>
      </div>}
      {currentDailyPlan && <button disabled={busy} onClick={() => {setError('');setReviewOpen(true);}}>
        {closed ? 'Día cerrado · Ver revisión' : 'Revisar y cerrar'}
      </button>}
      {!choices.length && <p>Elige actividades de la lista maestra.</p>}
      {choices.map((e,index) => {
        const focused = dayFocus.get(activityId(e));
        const suggested = focused ? Math.ceil(Math.max(0,focused.estimate*60_000-focused.effectiveMs)/60_000) : 0;
        return <article key={e.id}><strong>{label(e)}</strong>
        {e.localState ? <>
          <p>{e.localState === 'pending' ? 'Elección pendiente de sincronizar' : 'La cuenta tiene otra versión de esta elección.'}</p>
          <button disabled={busy} onClick={() => discardLocalChoice(e)}>Quitar copia local</button>
        </> : <>
        {resolve(e)?.done && <small>Completada</small>}
        {important.includes(e.id) && <small>Importante</small>}
        {focused && <p>{focused.runs} sesiones · {Math.floor(focused.effectiveMs/60_000)} min efectivos · {focused.reserved} min reservados</p>}
        <div><button disabled={closed} onClick={() => openDraft(e)}>{e.minutes} min</button>
        {!closed && suggested > 0 && suggested !== e.minutes && resolve(e)?.done === false &&
          <button onClick={() => openDraft({...e,minutes:suggested})}>Ajustar restante · {suggested} min</button>}
        <button onClick={() => create('block',resolve(e)?.id ?? e.activity,e.minutes)}>Reservar</button>
        <button disabled={busy || closed} onClick={() => save(e,true)}>Quitar del día</button></div>
        {currentDailyPlan && !closed && <div>
          <button disabled={busy || index === 0} onClick={() => moveChoice(index,index-1)}>Subir</button>
          <button disabled={busy || index === choices.length-1} onClick={() => moveChoice(index,index+1)}>Bajar</button>
          <button aria-pressed={important.includes(e.id)} disabled={busy} onClick={() => saveDailyPlan(choiceIds,
            important.includes(e.id) ? important.filter(id => id !== e.id) : [...important,e.id])}>Importante</button>
          {resolve(e)?.done !== true && <button disabled={busy} onClick={() => {
            setError('');setReplan({entry:e,day:shift(day,1)});
          }}>Reprogramar</button>}
        </div>}</>}</article>;
      })}
    </section><section><h2>Lista maestra</h2>
      <form onSubmit={e => {e.preventDefault(); void request(parent ? 'step' : 'create', parent ?? undefined, capture);}}>
        {parent && <p>Nuevo paso de {parent.title} <button type="button" onClick={() => setParent(null)}>Cancelar</button></p>}
        <input required maxLength={250} placeholder={parent ? 'Nombre del paso' : 'Nueva tarea'} aria-label="Nueva actividad"
          value={capture} onChange={e => setCapture(e.target.value)}/>
        <button disabled={busy || !capture.trim()}>Añadir</button>
      </form>
      {pending.length > 0 && <p role="status">{pending.length === 1 ? '1 cambio pendiente' : pending.length+' cambios pendientes'}. Abre TrackMaster en Android para sincronizar.</p>}
      {conflict && <p role="alert">Android detectó una edición más reciente. Revisa la tarea antes de repetir el cambio. <button onClick={() => setConflict(false)}>Cerrar</button></p>}
      <input placeholder="Buscar por actividad, área, proyecto o prioridad" aria-label="Buscar actividades" value={search} onChange={e => setSearch(e.target.value)}/>
      <button onClick={() => setShowDone(!showDone)}>{showDone ? 'Ver pendientes' : 'Ver completadas'}</button>
      <div className="deadline-filter"><label>Entrega respecto al {short(day)}
        <select value={filter} onChange={e => setFilter(e.target.value)}>
          {['Todas','Vencidas','Ese día','Próximos 7 días','Resto del mes','Más adelante','Sin fecha'].map(f => <option key={f}>{f}</option>)}
        </select></label>
        <label>Orden<select value={sort} onChange={e => setSort(e.target.value as typeof sort)}>
          <option value="due">Entrega</option><option value="title">Actividad</option><option value="priority">Prioridad</option>
          <option value="project">Proyecto</option><option value="area">Área</option><option value="estimate">Estimación</option>
        </select></label>
        {(['priority','project','area'] as const).map((field,index) => <label key={field}>{['Prioridad','Proyecto','Área'][index]}
          <select value={category[field]} onChange={e => setCategory({...category,[field]:e.target.value})}>
            <option value="">Sin filtro</option>
            {[...new Set(tasks.map(t => t[field]).filter(Boolean))].sort().map(value => <option key={value}>{value}</option>)}
          </select></label>)}
      </div>
      <h3>Impacto y esfuerzo</h3>
      <p>Impacto alto de 4 a 5. Esfuerzo bajo de hasta 60 minutos. Solo tareas pendientes.</p>
      <div className="impact-matrix">
        {quadrants.map(q => <button type="button" key={q} aria-pressed={matrix===q} onClick={() => {setShowDone(false);setMatrix(matrix===q?null:q);}}>
          {quadrantLabels[q]} ({matrixTasks.filter(t=>impactQuadrant(t.impact,t.estimate)===q).length})
        </button>)}
      </div>
      {matrix !== null && <button type="button" onClick={()=>setMatrix(null)}>Quitar filtro de matriz</button>}
      {!visibleTasks.length && <p>Sin actividades para esta selección.</p>}
      {!!visibleTasks.length && <div role="table" aria-label="Lista maestra de actividades" className="master-table">
      <div role="row" className="master-heading">
        {['Actividad','Prioridad','Proyecto','Área','Entrega','Estimación','Acciones'].map(label => <span key={label} role="columnheader">{label}</span>)}
      </div>
      {visibleTasks.map(t => <article role="row" key={t.id} className={'master-row' + (t.stepId ? ' master-step' : '')}>
        <strong role="cell">{t.title}{!t.stepId && !t.done && dependenciesPending(t).length > 0 &&
          <small> · {dependenciesPending(t).length} dependencias pendientes</small>}</strong>
        <small role="cell">{t.priority || '-'}{!t.stepId && <><br/>Impacto: {t.impact ?? '-'}<br/>Importancia: {t.importance ?? '-'}</>}</small>
        <small role="cell">{t.project || '—'}</small>
        <small role="cell">{t.area || '—'}</small>
        <small role="cell" className={!t.done && t.due && t.due < today() ? 'late' : ''}>{t.due || 'Sin fecha'} {t.time}</small>
        <small role="cell">{t.estimate == null ? '—' : t.estimate+' min'}</small>
        <div role="cell">
          {!t.stepId && tasks.some(s => s.stepId && s.taskId === t.id) && <button aria-expanded={!collapsed.includes(t.id)}
            onClick={() => setCollapsed(list => list.includes(t.id) ? list.filter(id => id !== t.id) : [...list,t.id])}>Subtareas</button>}
          <button disabled={busy || hasPendingEdit(t)} onClick={() => {setError('');setEditTask(t);}}>{t.stepId ? 'Estimar' : 'Editar'}</button>
          {!t.stepId && <button disabled={busy || hasPendingEdit(t)} onClick={() => {setError('');setEditDependencies(t);}}>Dependencias</button>}
          {!t.done && (chosenIds.has(t.id) ? <small>En agenda</small> : <button disabled={closed} onClick={() => create('choice',t.id,t.estimate ?? 30)}>Elegir</button>)}
          {!t.done && !t.stepId && <button onClick={() => setParent(t)}>+ Paso</button>}
          <button disabled={busy || hasPendingEdit(t)}
            onClick={() => request(t.done ? 'reopen' : 'complete', t)}>{t.done ? 'Reabrir' : 'Completar'}</button>
        </div>
      </article>)}</div>}</section></div>
    {editTask && <div className="modal-backdrop"><form role="dialog" aria-label={editTask.stepId ? 'Estimar paso' : 'Editar tarea'} className="detail"
      onSubmit={e => { e.preventDefault(); void request('edit',editTask,JSON.stringify(editTask.stepId ? {
        stepId: editTask.stepId, estimate: editTask.estimate,
      } : {
        title:editTask.title.trim(),priority:editTask.priority,project:editTask.project,area:editTask.area,due:editTask.due,estimate:editTask.estimate,impact:editTask.impact,importance:editTask.importance,
      })); }}>
      <h2>{editTask.stepId ? editTask.title : 'Editar tarea'}</h2>
      {!editTask.stepId && <>
      <label>Actividad<input required maxLength={250} value={editTask.title} onChange={e => setEditTask({...editTask,title:e.target.value})}/></label>
      <label>Prioridad<select value={editTask.priority} onChange={e => setEditTask({...editTask,priority:e.target.value})}>
        <option value="">Sin prioridad</option><option>Alta</option><option>Media</option><option>Baja</option>
      </select></label>
      <label>Impacto (1–5)<select value={editTask.impact ?? ''} onChange={e=>setEditTask({...editTask,impact:readScore(e.target.value)})}><option value="">Sin valorar</option>{[1,2,3,4,5].map(v=><option key={v}>{v}</option>)}</select></label>
      <label>Importancia (1–5)<select value={editTask.importance ?? ''} onChange={e=>setEditTask({...editTask,importance:readScore(e.target.value)})}><option value="">Sin valorar</option>{[1,2,3,4,5].map(v=><option key={v}>{v}</option>)}</select></label>
      {(['project', 'area'] as const).map((field, index) => <label key={field}>{index === 0 ? 'Proyecto' : 'Área'}
        <input list={'task-' + field} maxLength={80} value={editTask[field]} onChange={e => setEditTask({...editTask,[field]:e.target.value})}/>
        <datalist id={'task-' + field}>{[...new Set(roots.map(task => task[field]).filter(Boolean))].sort()
          .map(value => <option key={value} value={value}/>)}</datalist>
      </label>)}
      <label>Entrega<input type="date" value={editTask.due} onChange={e => setEditTask({...editTask,due:e.target.value})}/></label>
      </>}
      <label>Estimación en minutos<input type="number" min={1} max={1440} value={editTask.estimate ?? ''} onChange={e => setEditTask({...editTask,estimate:e.target.value ? e.target.valueAsNumber : null})}/></label>
      {error && <p role="alert">{error}</p>}
      <button className="primary" disabled={busy || !editTask.title.trim()}>Guardar</button>
      <button type="button" disabled={busy} onClick={() => {setError('');setEditTask(null);}}>Cancelar</button>
    </form></div>}
    {editDependencies && <div className="modal-backdrop"><form role="dialog" aria-label="Dependencias" className="detail"
      onSubmit={e => { e.preventDefault(); void request('edit', editDependencies,
        JSON.stringify({prerequisites: editDependencies.prerequisites})); }}>
      <h2>Depende de</h2>
      {roots.filter(t => t.id !== editDependencies.id).map(t => {
        const checked = editDependencies.prerequisites.includes(t.id);
        return <label key={t.id}><span><input type="checkbox" checked={checked} disabled={busy || !checked &&
          (editDependencies.prerequisites.length >= 30 || dependsOn(t.id, editDependencies.id, dependencyGraph))}
          onChange={e => setEditDependencies({...editDependencies, prerequisites: e.target.checked
            ? [...editDependencies.prerequisites, t.id] : editDependencies.prerequisites.filter(id => id !== t.id)})}/> {t.title}</span></label>;
      })}
      {editDependencies.prerequisites.filter(id => !lookup.has(id)).map(id =>
        <button type="button" key={id} disabled={busy} onClick={() => setEditDependencies({...editDependencies,
          prerequisites: editDependencies.prerequisites.filter(value => value !== id)})}>
          Quitar vínculo · {dependencyGraph.get(id)?.title ?? 'Tarea no disponible'}
        </button>)}
      {error && <p role="alert">{error}</p>}
      <button className="primary" disabled={busy}>Guardar</button>
      <button type="button" disabled={busy} onClick={() => {setError('');setEditDependencies(null);}}>Cancelar</button>
    </form></div>}
    {reviewOpen && <div className="modal-backdrop">
      <form role="dialog" aria-label="Revisión del día" className="detail"
        onSubmit={e => {e.preventDefault(); void saveReview();}}>
        <h2>{closed ? 'Revisión del día' : 'Revisar y cerrar el día'}</h2>
        <p>{review.completed} hechas · {review.pending} pendientes</p>
        {review.unavailable > 0 && <p>{review.unavailable} actividades sin datos de estado</p>}
        <p>{review.plannedMinutes} min previstos · {review.pendingMinutes} min pendientes</p>
        {!closed && review.pending > 0 && <p>Puedes reprogramar las pendientes antes de cerrar.</p>}
        {error && <p role="alert">{error}</p>}
        <button className="primary" disabled={busy || !closed && choices.some(choice => choice.localState)}>
          {closed ? 'Reabrir día' : 'Cerrar día'}
        </button>
        <button type="button" disabled={busy} onClick={() => {setError('');setReviewOpen(false);}}>Volver</button>
      </form>
    </div>}
    {replan && <div className="modal-backdrop">
      <form role="dialog" aria-label="Reprogramar elección" className="detail"
        onSubmit={e => {e.preventDefault(); void rescheduleChoice(replan.entry,replan.day);}}>
        <h2>Reprogramar elección</h2>
        <p>{label(replan.entry)} · {replan.entry.minutes} min</p>
        <label>Día nuevo<input required type="date" value={replan.day}
          onChange={e => setReplan({...replan,day:e.target.value})}/></label>
        <p>Las reservas conservan su horario.</p>
        {replanDue && replan.day > replanDue && <p className="late">La entrega es el {replanDue}.</p>}
        {!!replanCapacity?.excess && <p className="late">El día nuevo quedaría con {replanCapacity.excess} min de sobrecarga.</p>}
        {error && <p role="alert">{error}</p>}
        <button className="primary" disabled={busy || !replan.day || replan.day === replan.entry.day}>Mover elección</button>
        <button type="button" disabled={busy} onClick={() => {setError('');setReplan(null);}}>Cancelar</button>
      </form>
    </div>}
    {draft && <div className="modal-backdrop"><form role="dialog" aria-label="Planificar" className="detail"
      onSubmit={e => {e.preventDefault(); if(draft.kind==='block') void saveCalendar(draft); else void save(draft);}}>
      <h2>{draft.activity ? label(draft) : editingSeries && !draft.occurrenceDay ? 'Editar serie' : draft.occurrenceDay ? 'Editar esta fecha' : 'Compromiso'}</h2>
      {!draft.activity && <label>Nombre<input required maxLength={250} value={draft.title} onChange={e => setDraft({...draft,title:e.target.value})}/></label>}
      {draft.kind === 'block' && <><label>Día<input required type="date" value={draft.day} onChange={e => setDraft({...draft,day:e.target.value})}/></label>
        <label>Inicio<input required type="time" value={clock(draft.start)} onChange={e => {if (e.target.value) setDraft({...draft,start:e.target.valueAsNumber / 60000});}}/></label></>}
      <label>Minutos<input type="number" required min={1} max={1440-Math.max(0,draft.start)} value={draft.minutes || ''} onChange={e => setDraft({...draft,minutes:Number(e.target.value)})}/></label>
      {draft.kind === 'block' && series !== null && <>
        <label>Tipo<select value={(draft.flexible ?? !!draft.activity) ? 'flexible' : 'fixed'}
          onChange={e=>setDraft({...draft,flexible:e.target.value==='flexible'})}>
          <option value="fixed">Fijo</option><option value="flexible">Flexible</option>
        </select></label>
        <label>Categoría<select value={draft.category ?? 'general'}
          onChange={e=>setDraft({...draft,category:e.target.value as CalendarCategory})}>
          {(Object.keys(calendarCategories) as CalendarCategory[]).map(category=>
            <option value={category} key={category}>{calendarCategories[category]}</option>)}
        </select></label>
        {editingSeries && draft.occurrenceDay ? <div>
          <p>Cambios para {draft.occurrenceDay}.</p>
          <button type="button" disabled={busy} onClick={() => openDraft({...editingSeries.block,seriesId:editingSeries.block.id},editingSeries)}>
            Editar serie
          </button>
          <button type="button" disabled={busy} onClick={()=>setConfirmEnd(true)}>Terminar desde esta fecha</button>
          {confirmEnd && <p>Se retiran las ocurrencias desde {draft.occurrenceDay}.
            <button type="button" disabled={busy} onClick={()=>void saveCalendar(draft,'end')}>Terminar serie</button>
            <button type="button" disabled={busy} onClick={()=>setConfirmEnd(false)}>Volver</button>
          </p>}
        </div> : <>
          <label>Repetir<select value={repeat} onChange={e=>setRepeat(e.target.value as Repeat | '')}>
            {!editingSeries && <option value="">Una vez</option>}
            {(Object.keys(repeatLabels) as Repeat[]).map(option=><option value={option} key={option}>{repeatLabels[option]}</option>)}
          </select></label>
          {repeat && <label>Fecha de fin opcional<input type="date" min={draft.day} value={repeatUntil}
            onChange={e=>setRepeatUntil(e.target.value)}/></label>}
        </>}
      </>}
      {draft.kind === 'block' && !previewAvailable && <p>Comprobando disponibilidad del día.</p>}
      {draft.kind === 'block' && draft.minutes > 0 && editBlocks.filter(block=>calendarOverlap(block,draft)).map(b =>
          <p key={b.id} role="status" className="late">Coincide con {label(b)} ({clock(b.start)}–{clock(b.start+b.minutes)})</p>)}
      {draft.kind === 'block' && (draft.flexible ?? !!draft.activity) && previewAvailable && draftSlot && draftSlot.start !== draft.start &&
        <button type="button" disabled={busy} onClick={()=>setDraft({...draft,start:draftSlot.start})}>
          Usar hueco de las {clock(draftSlot.start)}
        </button>}
      {error && <p role="alert">{error}</p>}
      <button disabled={busy || (!draft.activity && !draft.title.trim())} className="primary">Guardar</button>
      <button disabled={busy} type="button" onClick={() => {setDraft(null);setError('');}}>Cancelar</button>
      {draft.occurrenceDay && <button disabled={busy} type="button" onClick={()=>void saveCalendar(draft,'skip')}>Omitir fecha</button>}
      {draft.revision > 0 && !editingSeries && <button disabled={busy} type="button" onClick={() => save(draft,true)}>Eliminar</button>}
    </form></div>}
  </section>;
}
