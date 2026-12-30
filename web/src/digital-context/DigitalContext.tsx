import { useEffect, useState } from 'react';
import { collection, getDocs, limit, orderBy, query } from 'firebase/firestore';
import { BraveAdvice, type BraveAdviceSession } from './BraveAdvice';
import type { BraveAdviceTab, BraveSummary } from './brave-advice';
import { database } from '../firebase';
import type { Report } from '../assistant/engine';
import { SleepHistory } from './SleepHistory';
import type { LocalCalendar } from './LocalCalendar';
import './digital-context.css';

type Command = 'status' | 'analyze' | 'group' | 'sort' | 'organize';
type BraveResponse = { history?: BraveSummary[]; tabs?: BraveAdviceTab[] };
type WindowsUsage = {
  enabled: boolean; running: boolean; error: string;
  history: Record<string, { idleSeconds: number; apps: Record<string, number> }>;
};
type AppCategory = 'productive' | 'distraction';
const categoryKey = 'trackmaster-windows-app-categories';

function readCategories(): Record<string, AppCategory> {
  try { return JSON.parse(localStorage.getItem(categoryKey) ?? '{}') ?? {}; }
  catch { return {}; }
}

function braveRequest(command: Command | 'advice-tabs'): Promise<BraveResponse> {
  return new Promise((resolve, reject) => {
    const id = crypto.randomUUID();
    function receive(event: Event) {
      let response;
      try { response = JSON.parse((event as CustomEvent).detail); } catch { return; }
      if (response?.id !== id) return;
      clearTimeout(timeout);
      document.removeEventListener('trackmaster-context-response', receive);
      if (response.error) reject(new Error(response.error));
      else {
        const history = Array.isArray(response.history) ? response.history as BraveSummary[] : undefined;
        const tabs = Array.isArray(response.tabs) ? response.tabs as BraveAdviceTab[] : undefined;
        if (command === 'advice-tabs' ? tabs : history) resolve({ history, tabs });
        else reject(new Error('La extensión devolvió una respuesta incompleta.'));
      }
    }
    const timeout = setTimeout(() => {
      document.removeEventListener('trackmaster-context-response', receive);
      reject(new Error('Activa la extensión en Brave y recarga TrackMaster.'));
    }, command === 'status' || command === 'advice-tabs' ? 3500 : 60000);
    document.addEventListener('trackmaster-context-response', receive);
    document.dispatchEvent(new CustomEvent('trackmaster-context-request', { detail: JSON.stringify({ id, command }) }));
  });
}

const local = ['http://localhost:5173', 'http://127.0.0.1:5173'].includes(window.location.origin);
const minutes = (seconds: number) => `${Math.round(seconds / 60)} min`;

function recommendations(summary: BraveSummary, report?: Report) {
  const ideas: string[] = [];
  if (summary.groupable) ideas.push(`Agrupa ${summary.groupable} pestañas abiertas por tema para retomar cada proyecto desde su grupo.`);
  if (summary.duplicateBookmarks || summary.duplicateTabs) ideas.push('Revisa los duplicados antes de cerrar pestañas o eliminar marcadores.');
  if (summary.inactive) ideas.push(`Revisa las ${summary.inactive} pestañas sin actividad desde hace al menos siete días.`);
  if (summary.projects.some(project => project.name === 'Aprendizaje')) {
    ideas.push(report && report.metrics.tasks.planned > report.metrics.tasks.completed
      ? `Cruza los cursos abiertos con las tareas pendientes del informe del ${report.periodStart} antes de elegir cuál retomar.`
      : 'Revisa las pestañas de aprendizaje y elige un curso para retomar.');
  }
  if (report?.metrics.focusSeconds === 0 && summary.groupable) {
    ideas.push('Reserva un bloque de Focus para una sola prioridad del informe seleccionado.');
  }
  if (report?.evidence.some(item => item.completed < item.eligible) && summary.inactive) {
    ideas.push('Revisa si alguna pestaña pendiente te ayuda con un hábito del informe antes de retomarla.');
  }
  return ideas;
}

export function DigitalContext({ report, compact = false, uid, dataset, externalCalendar, setExternalCalendar, advice }: {
  report?: Report; compact?: boolean; uid?: string; dataset?: string;
  externalCalendar?: LocalCalendar; setExternalCalendar?:(calendar?: LocalCalendar)=>void;
  advice?: BraveAdviceSession;
}) {
  const [history, setHistory] = useState<BraveSummary[]>([]);
  const [windows, setWindows] = useState<WindowsUsage>();
  const [busy, setBusy] = useState<Command>();
  const [windowsBusy, setWindowsBusy] = useState(false);
  const [error, setError] = useState('');
  const [period, setPeriod] = useState(1);
  const [categories, setCategories] = useState(readCategories);
  const [calendarError, setCalendarError] = useState('');
  const [calendarLoading, setCalendarLoading] = useState(false);
  const summary = history[0];
  const ideas = summary ? recommendations(summary, report) : [];

  useEffect(() => {
    if (!local) return;
    let active = true;
    void braveRequest('status').then(({ history }) => {
      if (active && history) setHistory(history.sort((a, b) => b.at - a.at));
    }).catch(() => {});
    return () => { active = false; };
  }, []);

  useEffect(() => {
    if (!local) return;
    const controller = new AbortController();
    const refresh = () => fetch('/__trackmaster/windows-context', { signal: controller.signal })
      .then(response => response.ok && response.headers.get('content-type')?.includes('application/json') ? response.json() : undefined)
      .then(setWindows).catch(() => {});
    void refresh();
    const timer = compact ? undefined : setInterval(refresh, 15000);
    return () => { controller.abort(); clearInterval(timer); };
  }, [compact]);

  async function run(command: Command) {
    setBusy(command); setError('');
    try {
      const response = await braveRequest(command);
      if (response.history) setHistory(response.history.sort((a, b) => b.at - a.at));
      return response;
    }
    catch (failure) { setError((failure as Error).message); }
    finally { setBusy(undefined); }
  }

  async function latestReport() {
    if (report || !database || !uid || !dataset) return report;
    try {
      const rows = await getDocs(query(collection(database, 'users', uid, 'datasets', dataset, 'reports'),
        orderBy('periodStart', 'desc'), limit(1)));
      return rows.docs[0]?.data() as Report | undefined;
    } catch { return undefined; }
  }

  function organizeWithGemini() {
    if (!advice) { void run('organize'); return; }
    void advice.consult(async () => {
      const response = await run('organize');
      const latest = response?.history?.[0];
      if (!latest) return;
      return { summary: latest, report: await latestReport(), tabs: response.tabs, organized: true };
    });
  }

  function consultGemini() {
    if (!advice || !summary) return;
    void advice.consult(async () => {
      const [tabs, selectedReport] = await Promise.all([
        braveRequest('advice-tabs').then(response => response.tabs).catch(() => undefined), latestReport(),
      ]);
      return { summary, report: selectedReport, tabs };
    });
  }

  const organizeButton = summary && <button type="button" className="primary"
    disabled={Boolean(busy) || advice?.pending || (!summary.groupable && !summary.sortableFolders)}
    onClick={organizeWithGemini}>{busy === 'organize' ? 'Organizando…' : 'Organizar Brave'}</button>;

  async function toggleWindows() {
    setWindowsBusy(true);
    try {
      const response = await fetch('/__trackmaster/windows-context', {
        method: 'POST', headers: { 'x-trackmaster-monitor': windows?.running ? 'off' : 'on' },
      });
      if (!response.ok) throw new Error();
      setWindows(await response.json());
    } catch { setError('No se pudo cambiar el seguimiento de Windows.'); }
    finally { setWindowsBusy(false); }
  }

  function categorize(app: string, value: string) {
    const next = { ...categories };
    if (value === 'productive' || value === 'distraction') next[app] = value;
    else delete next[app];
    try {
      localStorage.setItem(categoryKey, JSON.stringify(next));
      setCategories(next);
    } catch { setError('No se pudo guardar la categoría de la aplicación.'); }
  }

  if (compact) {
    const observed = report && Object.entries(windows?.history ?? {})
      .filter(([day]) => day >= report.periodStart && day <= report.periodEnd);
    const activeSeconds = observed?.length
      ? observed.reduce((total, [, usage]) => total + Object.values(usage.apps).reduce((sum, seconds) => sum + seconds, 0), 0)
      : null;
    return summary || activeSeconds !== null ? <aside className="digital-suggestions">
      <h3>Contexto digital</h3>
      {summary && <>
        <p>Análisis de Brave del {new Date(summary.at).toLocaleString('es')}.</p>
        {ideas.length > 0 && <ul>{ideas.map(idea => <li key={idea}>{idea}</li>)}</ul>}
      </>}
      {report && activeSeconds !== null && <p>En el período del informe · {minutes(activeSeconds)} de actividad observada en Windows y {minutes(report.metrics.focusSeconds)} registrados en Focus.</p>}
      {organizeButton}
      {error && <p className="error" role="alert">{error}</p>}
      {summary && advice && <BraveAdvice session={advice} onConsult={consultGemini} />}
    </aside> : null;
  }

  const days = Array.from({ length: period }, (_, index) => {
    const date = new Date();
    date.setDate(date.getDate() - index);
    return date.toLocaleDateString('sv-SE');
  });
  const totals = new Map<string, number>();
  let idle = 0;
  let tracked = 0;
  for (const day of days) {
    const usage = windows?.history[day];
    if (!usage) continue;
    tracked++;
    idle += usage.idleSeconds;
    for (const [app, seconds] of Object.entries(usage.apps)) totals.set(app, (totals.get(app) ?? 0) + seconds);
  }
  const active = [...totals.values()].reduce((total, seconds) => total + seconds, 0);
  const classified = { productive: 0, distraction: 0 };
  for (const [app, seconds] of totals) {
    const category = Object.hasOwn(categories, app) ? categories[app] : undefined;
    if (category === 'productive' || category === 'distraction') classified[category] += seconds;
  }
  const rows = history.filter(row => days.includes(new Date(row.at).toLocaleDateString('sv-SE')));
  return <section className="digital-context">
    <div className="page-heading"><div><h1>Centro de Contexto Digital</h1>
      <p>Organiza tu espacio en Brave y consulta la actividad de Windows.</p></div></div>
    {uid && <SleepHistory key={uid + '/' + dataset} uid={uid} dataset={dataset} />}
    {setExternalCalendar && <section className="records-panel">
      <h2>Calendario externo</h2>
      <p>{externalCalendar ? externalCalendar.name+' · '+externalCalendar.eventCount+' eventos' :
        'Abre un archivo .ics para consultar sus eventos y sus cruces en Agenda.'}</p>
      <label>Calendario .ics <input type="file" accept=".ics,text/calendar" disabled={calendarLoading}
        onChange={async e=>{
          const file=e.currentTarget.files?.[0];
          e.currentTarget.value='';
          if (!file) return;
          setCalendarError('');
          setCalendarLoading(true);
          try {
            if (file.size>10*1024*1024) throw Error('El archivo supera 10 MB.');
            const {readLocalCalendar}=await import('./LocalCalendar');
            setExternalCalendar(readLocalCalendar(await file.text(),file.name));
          } catch (failure) {
            setCalendarError(failure instanceof Error && failure.message.startsWith('El archivo') ?
              failure.message : 'No se pudo leer este archivo iCalendar.');
          } finally {setCalendarLoading(false);}
        }}/></label>
      {externalCalendar && <button type="button" onClick={()=>setExternalCalendar()}>Retirar calendario</button>}
      {calendarError && <p role="alert">{calendarError}</p>}
    </section>}
    {!local ? <div className="notice">Abre TrackMaster con el lanzador de PC para usar Brave y Windows.</div> : <>
      <section className="records-panel">
        <div className="panel-heading"><div><h2>Brave</h2><p>{summary
          ? `Último análisis · ${new Date(summary.at).toLocaleString('es')}`
          : 'Carga la carpeta web/brave-context desde brave://extensions y recarga TrackMaster.'}</p></div>
          <div className="digital-actions">
            <button className="secondary" disabled={Boolean(busy)} onClick={() => void run('analyze')}>{busy === 'analyze' ? 'Analizando…' : 'Analizar ahora'}</button>
            {organizeButton}
          </div>
        </div>
        {summary && <div className="digital-grid">
          <div><h3>Pestañas y grupos</h3><p>{summary.tabs} abiertas · {summary.grouped} grupos · {summary.duplicateTabs} duplicadas</p>
            <button className="secondary" disabled={Boolean(busy) || !summary.groupable} onClick={() => void run('group')}>
              Agrupar {summary.groupable} pestañas
            </button>
          </div>
          <div><h3>Marcadores</h3><p>{summary.bookmarks} enlaces · {summary.duplicateBookmarks} duplicados</p>
            <button className="secondary" disabled={Boolean(busy) || !summary.sortableFolders} onClick={() => void run('sort')}>
              Ordenar enlaces en {summary.sortableFolders} carpetas
            </button>
          </div>
          {!!summary.projects.length && <div><h3>Temas abiertos</h3><ul>{summary.projects.map(project => <li key={project.name}>{project.name} · {project.count}</li>)}</ul></div>}
          {!!ideas.length && <div><h3>Sugerencias</h3><ul>{ideas.map(idea => <li key={idea}>{idea}</li>)}</ul></div>}
        </div>}
        {summary && advice && <div className="digital-suggestions"><BraveAdvice session={advice} /></div>}
      </section>
      <section className="records-panel">
        <div className="panel-heading"><div><h2>Actividad de Windows</h2><p>{windows?.running
          ? 'Seguimiento activo mientras el lanzador esté abierto.'
          : windows ? 'Seguimiento pausado. Se guardan los tiempos por aplicación en este PC.' : 'Disponible en el lanzador de TrackMaster para PC.'}</p></div>
          {windows && <button className="secondary" disabled={windowsBusy} onClick={() => void toggleWindows()}>
            {windows.enabled && windows.running ? 'Pausar seguimiento' : windows.enabled ? 'Reintentar seguimiento' : 'Iniciar seguimiento'}
          </button>}
        </div>
        {windows?.error && <p className="error" role="alert">{windows.error}</p>}
        <div className="filters"><label>Período<select value={period} onChange={event => setPeriod(Number(event.target.value))}>
          <option value={1}>Hoy</option><option value={7}>Últimos 7 días</option><option value={30}>Últimos 30 días</option>
        </select></label></div>
        {tracked > 0 && <div className="digital-grid">
          <div><h3>Tiempo observado</h3><p>{minutes(active)} activo · {minutes(idle)} inactivo · {tracked} días con datos</p>
            <p>{minutes(classified.productive)} productivo · {minutes(classified.distraction)} de distracción · {minutes(active - classified.productive - classified.distraction)} sin clasificar</p>
          </div>
          <div><h3>Aplicaciones</h3><ul className="digital-app-times">{[...totals].sort((a, b) => b[1] - a[1])
            .map(([app, seconds]) => <li key={app}><span>{app} · {minutes(seconds)}</span>
              <select aria-label={`Categoría de ${app}`} value={Object.hasOwn(categories, app) ? categories[app] : ''} onChange={event => categorize(app, event.target.value)}>
                <option value="">Sin clasificar</option><option value="productive">Productivo</option><option value="distraction">Distracción</option>
              </select>
            </li>)}</ul></div>
        </div>}
        {rows.length > 0 && <details><summary>Historial de análisis de Brave</summary>
          <ul>{rows.map(row => <li key={row.at}>{new Date(row.at).toLocaleDateString('es')} · {row.tabs} pestañas · {row.duplicateTabs} duplicadas</li>)}</ul>
        </details>}
      </section>
      {error && <p className="error" role="alert">{error}</p>}
    </>}
  </section>;
}
