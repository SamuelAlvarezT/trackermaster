import { useEffect, useState } from 'react';
import { collection, limit, onSnapshot, orderBy, query, startAfter } from 'firebase/firestore';
import { database } from '../firebase';

type Session = { startMs: number; endMs: number; durationMs: number; source: string };
type Day = { day: string; zoneId: string; durationMs: number; sessions: Session[] };

const sources: Record<string, string> = {
  MANUAL: 'Manual',
  HEALTH_CONNECT: 'Health Connect',
  GOOGLE: 'Sensores de Google',
  PHONE: 'Inactividad del teléfono',
  LEGACY: 'Estimación antigua',
};
const pageSize = 30;

function duration(value: number) {
  const minutes = Math.floor(value / 60_000);
  return `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}

function timestamp(value: number, zoneId: string) {
  const options = { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' } as const;
  try { return new Intl.DateTimeFormat('es', { ...options, timeZone: zoneId }).format(value); }
  catch { return new Intl.DateTimeFormat('es', options).format(value); }
}

export function SleepHistory({ uid, dataset }: { uid: string; dataset?: string }) {
  const [cursors, setCursors] = useState<string[]>([]);
  const [rows, setRows] = useState<Day[]>();
  const [error, setError] = useState('');
  const cursor = cursors.at(-1);

  useEffect(() => {
    if (!database || !dataset) return;
    const path = collection(database, 'users', uid, 'datasets', dataset, 'sleep_days');
    const page = query(path, orderBy('day', 'desc'), ...(cursor ? [startAfter(cursor)] : []), limit(pageSize));
    return onSnapshot(page, snapshot => {
      setRows(snapshot.docs.map(record => record.data() as Day));
      setError('');
    }, () => setError('No se pudo consultar el sueño sincronizado.'));
  }, [uid, dataset, cursor]);

  const visible = rows?.filter(day => day.durationMs > 0);
  function changePage(next: string[]) {
    setRows(undefined);
    setError('');
    setCursors(next);
  }

  return <section className="records-panel">
    <div className="panel-heading"><div><h2>Sueño de Android</h2>
      <p>Historial sincronizado desde TrackMaster.</p></div></div>
    {error ? <p className="error" role="alert">{error}</p> : !dataset
      ? <p className="notice">Esperando el primer envío de Android.</p>
      : !visible ? <p className="notice">Consultando el historial…</p>
      : !visible.length ? <p className="notice">Sin sesiones en esta página. Activa la sincronización de sueño en Inicio de Android.</p>
      : <div className="digital-grid">{visible.map(day => <details key={day.day}>
        <summary>{day.day} · {duration(day.durationMs)}</summary>
        <ul>{day.sessions.map(session => <li key={session.startMs}>
          {timestamp(session.startMs, day.zoneId)} – {timestamp(session.endMs, day.zoneId)} · {duration(session.durationMs)} · {sources[session.source] ?? session.source}
        </li>)}</ul>
      </details>)}</div>}
    {(cursors.length > 0 || rows?.length === pageSize) && <div className="filters">
      <button className="secondary" disabled={!cursors.length} onClick={() => changePage(cursors.slice(0, -1))}>Más recientes</button>
      <button className="secondary" disabled={rows?.length !== pageSize}
        onClick={() => { const last = rows?.at(-1); if (last) changePage([...cursors, last.day]); }}>Más antiguas</button>
    </div>}
  </section>;
}
