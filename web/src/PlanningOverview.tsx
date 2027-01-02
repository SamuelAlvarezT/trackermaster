import { useEffect, useState } from 'react';
import { collection, onSnapshot, query, where } from 'firebase/firestore';
import { database } from './firebase';
import { today } from './model';
import { calendarRange, moveCalendar, shiftCalendarDay } from './planning-calendar';
import { closedMetrics, focusTotals, planningAdvice, readLinkedFocus, type LinkedFocus } from './planning-metrics';
import type { DailyPlan } from './daily-agenda';

export function useLinkedFocus(uid: string, dataset?: string, enabled = true) {
  const [snapshot, setSnapshot] = useState<{ scope:string; rows:LinkedFocus[] | null }>();
  const scope = `users/${uid}/datasets/${dataset}`;
  useEffect(() => {
    if (!database || !dataset || !enabled) return;
    return onSnapshot(query(collection(database, scope, 'focus_sessions'), where('deleted','==',false)), result =>
      setSnapshot({scope, rows:result.docs.flatMap(record => {
        const session = readLinkedFocus({...record.data(), id:record.id});
        return session ? [session] : [];
      })}), () => setSnapshot({scope,rows:null}));
  }, [scope,dataset,enabled]);
  return snapshot?.scope === scope ? snapshot.rows : null;
}

const displayMinutes = (ms: number) => Math.floor(ms / 60_000);

function trackedDay(value: unknown) {
  const epoch = Number(value);
  return Number.isFinite(epoch) && epoch > 0 ? today(new Date(epoch)) : '';
}

export function PlanningOverview({ uid, dataset, day, sessions, capacity, priority }: {
  uid:string; dataset:string; day:string; sessions?: LinkedFocus[] | null;
  capacity?:{ free:number; excess:number }; priority?:string;
}) {
  const week = calendarRange(day,'week');
  const [monthly, setMonthly] = useState(false);
  const start = monthly ? day.slice(0,7)+'-01' : week.start;
  const end = monthly ? moveCalendar(start,'month',1) : week.end;
  const previousStart = moveCalendar(start,monthly ? 'month' : 'week',-1);
  const [reviews, setReviews] = useState<DailyPlan[] | null>(null);
  const [moves, setMoves] = useState<number | null>(null);
  const [tasks, setTasks] = useState<Record<string,unknown>[] | null>(null);
  const [sleep, setSleep] = useState<{ day:string; durationMs:number }[]>([]);
  const ownSessions = useLinkedFocus(uid,dataset,sessions === undefined);
  const projection = sessions === undefined ? ownSessions : sessions;
  useEffect(() => {
    if (!database) return;
    const plan = `users/${uid}/plans/${dataset}`;
    const source = `users/${uid}/datasets/${dataset}`;
    const range = [where('day','>=',start), where('day','<',end)];
    const stops = [
      onSnapshot(query(collection(database,plan,'days'), ...range), result => setReviews(
        result.docs.map(record => record.data() as DailyPlan).filter(row => row.review)), () => setReviews(null)),
      onSnapshot(query(collection(database,plan,'reschedules'), ...range), {includeMetadataChanges:true}, result => {
        if (!result.metadata?.fromCache) setMoves(result.docs.length);
      }, () => setMoves(null)),
      onSnapshot(query(collection(database,source,'tasks'),where('deleted','==',false)), result => setTasks(
        result.docs.flatMap(record => record.data().data ?? [])), () => setTasks(null)),
      onSnapshot(query(collection(database,source,'sleep_days'), ...range), result => setSleep(result.docs.map(record =>
        record.data() as { day:string; durationMs:number })), () => setSleep([])),
    ];
    return () => stops.forEach(stop => stop());
  }, [uid,dataset,start,end]);
  const selectedReview = reviews?.find(row => row.day === day)?.review;
  const metrics = closedMetrics(reviews?.filter(row => row.day >= start && row.day < end).flatMap(row => row.review ?? []) ?? []);
  const totals = focusTotals(projection ?? [],start,end);
  const previous = focusTotals(projection ?? [],previousStart,start);
  const work = new Map<string, { title:string; ms:number; runs:number }>();
  const byImpact = new Map<number,number>();
  const impacts = new Map((tasks ?? []).map(task => [String(task.id),Number(task.impact)]));
  for (const row of totals) {
    const previous = work.get(row.key);
    work.set(row.key,{ title:row.title, ms:row.effectiveMs+(previous?.ms ?? 0), runs:row.runs+(previous?.runs ?? 0) });
    const impact = impacts.get(row.key.split('_')[0]) || 0;
    byImpact.set(impact,(byImpact.get(impact) ?? 0)+row.effectiveMs);
  }
  const inPeriod = (value:unknown) => { const date = trackedDay(value); return date >= start && date < end; };
  const highImpact = tasks?.filter(task => !task.cancelledAtEpoch && Number(task.impact) >= 4).reduce((sum,task) =>
    sum + Number(task.completed === '1' && inPeriod(task.completedAtEpoch)) +
    String(task.subtasksJson ?? '').split('\u001e').filter(raw => {
      const fields = raw.split('\u001f');
      return fields[0] && fields[1] === 'true' && inPeriod(fields[4]);
    }).length, 0);
  const pairedSleep = sleep.filter(sample => sample.durationMs > 0 && totals.some(row => row.day === sample.day));
  const advice = planningAdvice(capacity,priority,moves);
  return <section aria-label="Balance de planificación">
    <h2>Balance de planificación</h2>
    <div role="group" aria-label="Período del balance">
      <button aria-pressed={!monthly} onClick={() => setMonthly(false)}>Semana</button>
      <button aria-pressed={monthly} onClick={() => setMonthly(true)}>Mes</button>
    </div>
    <p>{start} a {shiftCalendarDay(end,-1)}</p>
    {selectedReview && <p>Cierre del {day} · {selectedReview.completed} hechas · {selectedReview.pending} pendientes</p>}
    <p>{metrics.known ? `Agenda cerrada: ${metrics.completed} de ${metrics.known} actividades evaluables completadas` :
      reviews ? 'Sin cierres con actividades evaluables.' : 'Cierres sin verificar.'}</p>
    {highImpact != null && <p>{highImpact} tareas o pasos de alto impacto completados</p>}
    <p>{moves == null ? 'Reprogramaciones sin verificar.' : `${moves} reprogramaciones registradas`}</p>
    {metrics.measured > 0 && <p>Sobrecarga en {metrics.overloaded} de {metrics.measured} cierres con medición.</p>}
    {totals.length ? <>
      <p>Focus vinculado · {totals.reduce((sum,row) => sum+row.estimate,0)} min estimados · {totals.reduce((sum,row) => sum+row.reserved,0)} min reservados · {displayMinutes(totals.reduce((sum,row) => sum+row.effectiveMs,0))} min efectivos</p>
      <ul>{[...byImpact].sort(([a],[b]) => (a || 6) - (b || 6)).map(([impact,ms]) =>
        <li key={impact}>{impact ? 'Impacto '+impact : 'Sin impacto registrado'} · {displayMinutes(ms)} min efectivos</li>)}</ul>
      <ul>{[...work].map(([key,row]) => <li key={key}>{row.title} · {row.runs} sesiones · {displayMinutes(row.ms)} min efectivos</li>)}</ul>
    </> : <p>{projection ? 'Sin sesiones de Focus vinculadas en el período.' : 'Sesiones sincronizadas sin verificar.'}</p>}
    {previous.length > 0 && <p>Período anterior · {displayMinutes(previous.reduce((sum,row) => sum+row.effectiveMs,0))} min efectivos</p>}
    {pairedSleep.length > 0 && <p>{pairedSleep.length} fechas de agenda con sueño y Focus vinculado · {(pairedSleep.reduce((sum,row) =>
      sum+row.durationMs,0)/pairedSleep.length/3_600_000).toFixed(1)} h de sueño medio · {displayMinutes(totals.filter(row =>
      pairedSleep.some(sample => sample.day === row.day)).reduce((sum,row) => sum+row.effectiveMs,0))} min efectivos</p>}
    {advice.length > 0 && <ul>{advice.map(text => <li key={text}>{text}</li>)}</ul>}
    {metrics.overloaded > 0 && <p>Revisa la carga de los días cerrados antes de repetir la misma planificación.</p>}
  </section>;
}
