import { useEffect, useState } from 'react';
import { addDoc, collection, doc, onSnapshot, query, runTransaction, serverTimestamp, where } from 'firebase/firestore';
import { database } from './firebase';
import { today } from './model';
import './planner.css';

type Activity = { id: string; title: string; done: boolean; due: string; time: string; revision: number;
  priority: string; project: string; area: string; estimate: number | null };
type Entry = { id: string; kind: 'choice' | 'block'; activity: string; day: string;
  title: string; start: number; minutes: number; revision: number };

export function taskRows(task: Record<string, string>, revision = 0): Activity[] {
  if (task.archived === '1' || task.cancelledAtEpoch != null) return [];
  const main = { id: task.id, title: task.title, done: task.completed === '1', due: task.plannedDate || '',
    time: task.plannedTimeMinutes == null ? '' : clock(Number(task.plannedTimeMinutes)), revision,
    priority: task.priority ?? '', project: task.project ?? '', area: task.area ?? '',
    estimate: Number(task.estimatedMinutes) || null };
  const steps = (task.subtasksJson || '').split('\u001e').filter(Boolean).map((raw, index) => {
    const [title, status] = raw.split('\u001f');
    return { ...main, id: task.id + '_' + index, title: task.title + ' › ' + title, done: status === 'true' };
  });
  return [main, ...steps];
}

const pad = (x: number) => String(x).padStart(2, '0');
const clock = (x: number) => pad(Math.floor(x / 60)) + ':' + pad(x % 60);
const date = (day: string) => new Date(day + 'T12:00:00Z');
const shift = (day: string, amount: number) => new Date(+date(day) + amount * 86400000).toISOString().slice(0, 10);
const short = (day: string) => date(day).toLocaleDateString('es', { weekday: 'short', day: 'numeric', timeZone: 'UTC' });

export function openSlots(blocks: Pick<Entry, 'start' | 'minutes'>[], from: number, until: number) {
  const slots: string[] = [];
  let cursor = from;
  for (const block of [...blocks].sort((a,b) => a.start - b.start)) {
    if (block.start >= until) break;
    if (block.start > cursor) slots.push(clock(cursor) + '–' + clock(block.start));
    cursor = Math.max(cursor, block.start + block.minutes);
  }
  if (cursor < until) slots.push(clock(cursor) + '–' + clock(until));
  return slots;
}

export function horizon(due: string, day: string) {
  if (!due) return 'Sin fecha';
  if (due < day) return 'Vencidas';
  if (due === day) return 'Ese día';
  return due <= shift(day, 7) ? 'Próximos 7 días' : 'Más adelante';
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

export function Planner({ uid, dataset }: { uid: string; dataset?: string }) {
  const [day, setDay] = useState(today);
  const [tasks, setTasks] = useState<Activity[]>([]);
  const [entries, setEntries] = useState<Entry[]>([]);
  const [draft, setDraft] = useState<Entry | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [search, setSearch] = useState('');
  const [capture, setCapture] = useState('');
  const [parent, setParent] = useState<Activity | null>(null);
  const [pending, setPending] = useState<string[]>([]);
  const [conflict, setConflict] = useState(false);
  const [showDone, setShowDone] = useState(false);
  const [filter, setFilter] = useState('Todas');
  const [category, setCategory] = useState({priority:'',project:'',area:''});
  const [collapsed, setCollapsed] = useState<string[]>([]);
  const [editTask, setEditTask] = useState<Activity | null>(null);
  const [sort, setSort] = useState<'title' | 'due' | 'priority' | 'project' | 'area' | 'estimate'>('due');
  const [timeline, setTimeline] = useState(false);
  const [hours, setHours] = useState([480, 1080]);
  const [retry, setRetry] = useState(0);
  const monday = shift(day, -((date(day).getUTCDay() + 6) % 7));
  const week = Array.from({length: 7}, (_, i) => shift(monday, i));
  const path = 'users/' + uid + '/plans/' + dataset + '/entries';
  useEffect(() => {
    if (!database || !dataset) return;
    const fail = () => setError('No se pudo cargar la lista de tareas. Comprueba tu conexión y los permisos.');
    return onSnapshot(query(collection(database, 'users', uid, 'datasets', dataset, 'tasks'), where('deleted', '==', false)),
      result => setTasks(result.docs.flatMap(row => taskRows(row.data().data, row.data().revision))), fail);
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
      await addDoc(collection(database, inbox), {
        action, title: title.trim(), activity: task?.id ?? '', revision: task?.revision ?? 0,
        created: serverTimestamp(), status: 'queued',
      });
      if (action === 'edit') setEditTask(null);
      else if (title) { setCapture(''); setParent(null); }
    } catch {
      setError('No se pudo enviar el cambio a Android.');
    } finally { setBusy(false); }
  }
  useEffect(() => {
    if (!database || !dataset) return;
    setEntries([]);
    return onSnapshot(query(collection(database, path), where('day', '>=', monday), where('day', '<', shift(monday, 7))),
      result => setEntries(result.docs.map(row => ({ ...row.data(), id: row.id } as Entry))),
      () => setError('Agenda no disponible. Comprueba la conexión y las reglas de Firebase.'));
  }, [path, monday, dataset, retry]);
  if (!dataset) return <section className="planner"><h1>Agenda</h1><p>Completa el primer envío desde Ajustes de Android para planificar con tus tareas.</p></section>;
  const lookup = new Map(tasks.map(t => [t.id, t]));
  const label = (e: Entry) => e.title || lookup.get(e.activity)?.title || 'Actividad no disponible';
  const choices = entries.filter(e => e.day === day && e.kind === 'choice');
  const blocks = entries.filter(e => e.kind === 'block').sort((a,b) => a.start - b.start);
  const remaining = choices.filter(e => lookup.get(e.activity)?.done === false).reduce((sum,e) => sum + e.minutes, 0);
  const slots = openSlots(blocks.filter(e => e.day === day), hours[0], hours[1]);
  const matching = tasks.filter(t => t.done === showDone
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
    const key = task.id.split('_')[0];
    groups.set(key,[...(groups.get(key) ?? []),task]);
  }
  const visible = [...groups].sort(([a],[b]) => compare(lookup.get(a)!,lookup.get(b)!))
    .flatMap(([id,group]) => !group.some(row => row.id === id) || !collapsed.includes(id) ? group : group.filter(row => row.id === id));
  const firstHour = Math.floor(Math.min(...hours,...blocks.map(b => b.start))/60);
  const lastHour = Math.ceil(Math.max(...hours,...blocks.map(b => b.start+b.minutes))/60);
  const ticks = Array.from({length:Math.max(1,lastHour-firstHour)},(_,i) => (firstHour+i)*60);
  function create(kind: Entry['kind'], activity = '', minutes = 30, targetDay = day, start = 540) {
    setDraft({ id: kind === 'choice' ? targetDay + '_' + activity : crypto.randomUUID(), kind, activity,
      title: '', day: targetDay, start: kind === 'choice' ? -1 : start, minutes, revision: 0 });
  }
  async function save(entry: Entry, remove = false) {
    if (!database || busy) return;
    setBusy(true);
    try {
      const {id, ...data} = entry;
      const ref = doc(database, path, id);
      await runTransaction(database, async tx => {
        const previous = await tx.get(ref);
        if ((previous.data()?.revision ?? 0) !== entry.revision) throw Error('conflict');
        if (remove) tx.delete(ref);
        else tx.set(ref, { ...data, title: data.title.trim(), revision: entry.revision + 1 });
      });
      setDraft(null);
      if (!remove) setDay(entry.day);
      setError('');
    } catch (failure) {
      setError(failure instanceof Error && failure.message === 'conflict'
        ? 'La actividad cambió en otro dispositivo. Vuelve a abrirla para editar su última versión.'
        : 'No se guardó el cambio. Comprueba la conexión y los permisos de tu cuenta.');
    } finally { setBusy(false); }
  }
  return <section className="planner">
    <header><h1>Agenda</h1><button onClick={() => setDay(today())}>Hoy</button>
      <button aria-label="Semana anterior" onClick={() => setDay(shift(day,-7))}>‹</button>
      <input aria-label="Día seleccionado" type="date" value={day} onChange={e => e.target.value && setDay(e.target.value)}/>
      <button aria-label="Semana siguiente" onClick={() => setDay(shift(day,7))}>›</button>
      <button aria-pressed={timeline} onClick={() => setTimeline(!timeline)}>{timeline ? 'Vista compacta' : 'Vista por horas'}</button>
      <button className="primary" onClick={() => create('block')}>+ Compromiso</button></header>
    {error && !draft && <p role="alert">{error} <button onClick={() => {setError(''); setRetry(retry+1);}}>Reintentar</button></p>}
    {timeline ? <div className="agenda-week hourly">
      <div><div className="tick-head">Hora</div>{ticks.map(t => <div key={t} className="tick">{clock(t)}</div>)}</div>
      {week.map(d => <div key={d} className={d === day ? 'chosen' : ''}>
        <button className="day-label" onClick={() => setDay(d)}>{short(d)}</button>
        <div className="time-track" onDragOver={e => {
          if (e.dataTransfer.types.includes('application/x-trackmaster-block')) e.preventDefault();
        }} onDrop={e => {
          const id = e.dataTransfer.getData('application/x-trackmaster-block');
          const block = blocks.find(b => b.id === id);
          if (!block) return;
          e.preventDefault();
          const offset = Math.max(0,e.clientY-e.currentTarget.getBoundingClientRect().top);
          const start = Math.min(1440-block.minutes,firstHour*60+Math.floor(offset/15)*15);
          setDraft({...block,day:d,start});
        }}>
          {ticks.map(t => <button key={t} aria-label={'Nuevo compromiso '+d+' '+clock(t)}
            onClick={() => create('block','',30,d,t)}>+</button>)}
          {lanes(blocks.filter(b => b.day === d)).map(({event:b,lane,count}) => {
            const range = clock(b.start)+'–'+clock(b.start+b.minutes);
            return <button key={b.id} className={b.activity ? 'reservation' : 'appointment'}
              title={range+' · '+label(b)} onClick={() => setDraft(b)} draggable
              onDragStart={e => {
                e.dataTransfer.setData('application/x-trackmaster-block',b.id);
                e.dataTransfer.effectAllowed='move';
              }}
              style={{top:b.start-firstHour*60,height:Math.max(3,b.minutes),left:lane*100/count+'%',width:100/count+'%'}}>
              <b>{range}</b>{label(b)}</button>;
          })}
        </div>
      </div>)}
    </div> : <div className="agenda-week">{week.map(d => <article key={d} className={d === day ? 'chosen' : ''}>
      <button className="day-label" onClick={() => setDay(d)}>{short(d)}</button>
      {blocks.filter(b => b.day === d).map(b => <button key={b.id} className={b.activity ? 'reservation' : 'appointment'}
        onClick={() => setDraft(b)}><b>{clock(b.start)}–{clock(b.start + b.minutes)}</b>{label(b)}</button>)}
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
    <div className="plan-columns"><section><h2>{day === today() ? 'Hoy' : short(day)} · {remaining} min pendientes</h2>
      {!choices.length && <p>Elige actividades de la lista maestra.</p>}
      {choices.map(e => <article key={e.id}><strong>{label(e)}</strong>
        {lookup.get(e.activity)?.done && <small>Completada</small>}
        <div><button onClick={() => setDraft(e)}>{e.minutes} min</button>
        <button onClick={() => create('block',e.activity,e.minutes)}>Reservar</button>
        <button disabled={busy} onClick={() => save(e,true)}>Quitar del día</button></div></article>)}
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
          {['Todas','Vencidas','Ese día','Próximos 7 días','Más adelante','Sin fecha'].map(f => <option key={f}>{f}</option>)}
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
      {!visible.length && <p>Sin actividades para esta selección.</p>}
      {!!visible.length && <div role="table" aria-label="Lista maestra de actividades" className="master-table">
      <div role="row" className="master-heading">
        {['Actividad','Prioridad','Proyecto','Área','Entrega','Estimación','Acciones'].map(label => <span key={label} role="columnheader">{label}</span>)}
      </div>
      {visible.map(t => <article role="row" key={t.id} className={'master-row' + (t.id.includes('_') ? ' master-step' : '')}>
        <strong role="cell">{t.title}</strong>
        <small role="cell">{t.priority || '—'}</small>
        <small role="cell">{t.project || '—'}</small>
        <small role="cell">{t.area || '—'}</small>
        <small role="cell" className={!t.done && t.due && t.due < today() ? 'late' : ''}>{t.due || 'Sin fecha'} {t.time}</small>
        <small role="cell">{t.estimate == null ? '—' : t.estimate+' min'}</small>
        <div role="cell">
          {!t.id.includes('_') && tasks.some(s => s.id.startsWith(t.id+'_')) && <button aria-expanded={!collapsed.includes(t.id)}
            onClick={() => setCollapsed(list => list.includes(t.id) ? list.filter(id => id !== t.id) : [...list,t.id])}>Subtareas</button>}
          {!t.id.includes('_') && <button disabled={busy || pending.includes(t.id)} onClick={() => {setError('');setEditTask(t);}}>Editar</button>}
          {!t.done && (choices.some(c => c.activity === t.id) ? <small>En agenda</small> : <button onClick={() => create('choice',t.id,t.estimate ?? 30)}>Elegir</button>)}
          {!t.done && !t.id.includes('_') && <button onClick={() => setParent(t)}>+ Paso</button>}
          <button disabled={busy || pending.some(id => id.split('_')[0] === t.id.split('_')[0])}
            onClick={() => request(t.done ? 'reopen' : 'complete', t)}>{t.done ? 'Reabrir' : 'Completar'}</button>
        </div>
      </article>)}</div>}</section></div>
    {editTask && <div className="modal-backdrop"><form role="dialog" aria-label="Editar tarea" className="detail"
      onSubmit={e => { e.preventDefault(); void request('edit',editTask,JSON.stringify({
        title:editTask.title.trim(),priority:editTask.priority,project:editTask.project,area:editTask.area,due:editTask.due,estimate:editTask.estimate,
      })); }}>
      <h2>Editar tarea</h2>
      <label>Actividad<input required maxLength={250} value={editTask.title} onChange={e => setEditTask({...editTask,title:e.target.value})}/></label>
      <label>Prioridad<select value={editTask.priority} onChange={e => setEditTask({...editTask,priority:e.target.value})}>
        <option value="">Sin prioridad</option><option>Alta</option><option>Media</option><option>Baja</option>
      </select></label>
      <label>Proyecto<input maxLength={80} value={editTask.project} onChange={e => setEditTask({...editTask,project:e.target.value})}/></label>
      <label>Área<input maxLength={80} value={editTask.area} onChange={e => setEditTask({...editTask,area:e.target.value})}/></label>
      <label>Entrega<input type="date" value={editTask.due} onChange={e => setEditTask({...editTask,due:e.target.value})}/></label>
      <label>Estimación en minutos<input type="number" min={1} max={1440} value={editTask.estimate ?? ''} onChange={e => setEditTask({...editTask,estimate:e.target.value ? e.target.valueAsNumber : null})}/></label>
      {error && <p role="alert">{error}</p>}
      <button className="primary" disabled={busy || !editTask.title.trim()}>Guardar</button>
      <button type="button" disabled={busy} onClick={() => {setError('');setEditTask(null);}}>Cancelar</button>
    </form></div>}
    {draft && <div className="modal-backdrop"><form role="dialog" aria-label="Planificar" className="detail" onSubmit={e => {e.preventDefault(); void save(draft);}}>
      <h2>{draft.activity ? label(draft) : 'Compromiso'}</h2>
      {!draft.activity && <label>Nombre<input required maxLength={250} value={draft.title} onChange={e => setDraft({...draft,title:e.target.value})}/></label>}
      {draft.kind === 'block' && <><label>Día<input required type="date" value={draft.day} onChange={e => setDraft({...draft,day:e.target.value})}/></label>
        <label>Inicio<input required type="time" value={clock(draft.start)} onChange={e => {if (e.target.value) setDraft({...draft,start:e.target.valueAsNumber / 60000});}}/></label></>}
      <label>Minutos<input type="number" required min={1} max={1440-Math.max(0,draft.start)} value={draft.minutes || ''} onChange={e => setDraft({...draft,minutes:Number(e.target.value)})}/></label>
      {draft.kind === 'block' && blocks.filter(b => b.id !== draft.id && b.day === draft.day
        && b.start < draft.start+draft.minutes && draft.start < b.start+b.minutes).map(b =>
          <p key={b.id} role="status" className="late">Coincide con {label(b)} ({clock(b.start)}–{clock(b.start+b.minutes)})</p>)}
      {error && <p role="alert">{error}</p>}
      <button disabled={busy || (!draft.activity && !draft.title.trim())} className="primary">Guardar</button>
      <button disabled={busy} type="button" onClick={() => {setDraft(null);setError('');}}>Cancelar</button>
      {draft.revision > 0 && <button disabled={busy} type="button" onClick={() => save(draft,true)}>Eliminar</button>}
    </form></div>}
  </section>;
}
