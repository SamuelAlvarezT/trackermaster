import { Center } from './Center';
import { DigitalContext } from '../digital-context/DigitalContext';
import type { BraveAdviceSession } from '../digital-context/BraveAdvice';
import { useEffect, useState } from 'react';
import { collection, doc, getDoc, limit, onSnapshot, orderBy, query, runTransaction, serverTimestamp, setDoc, where } from 'firebase/firestore';
import { database } from '../firebase';
import { addDays, localDay, type Policy, type Proposal, type Report } from './engine';
import { formatMinor } from '../model';
import { PlanningOverview } from '../PlanningOverview';

export function Review({ uid, datasetId, braveAdvice }: { uid: string; datasetId: string; braveAdvice?: BraveAdviceSession }) {
  const [reportRows, setReportRows] = useState<{ key: string; rows: Report[] }>({ key: '', rows: [] }), [selected, setSelected] = useState('');
  const [cadence, setCadence] = useState('daily');
  const [proposals, setProposals] = useState<Proposal[]>([]), [commands, setCommands] = useState<Record<string, string>>({});
  const [habits, setHabits] = useState<{ id: string; revision: number; data: Record<string, unknown> }[]>([]);
  const [policies, setPolicies] = useState<Record<string, Policy>>({});
  const [checked, setChecked] = useState<number[]>([]), [health, setHealth] = useState<Record<string, unknown>>({});
  const [error, setError] = useState(''), [busy, setBusy] = useState('');
  const [audioNotice,setAudioNotice]=useState('');
  const [planningOpen, setPlanningOpen] = useState(false);
  const base = `users/${uid}/datasets/${datasetId}`;
  const reportKey = `${base}/${cadence}`;
  const reportsLoaded = reportRows.key === reportKey;
  const reports = reportsLoaded ? reportRows.rows : [];
  const cadenceLabel = cadence === 'daily' ? 'diarias' : cadence === 'weekly' ? 'semanales' : 'mensuales';
  const report = reports.find(r => r.id === selected) ?? reports[0];
  const fail = () => setError('No se pudo completar la operación. Revisa conexión, cuenta y permisos.');
  useEffect(() => {
    if (!database) return;
    const stops = [
      onSnapshot(doc(database, base, 'agentState', 'current'), s => setHealth(s.data() ?? {}), fail),
      onSnapshot(query(collection(database, base, 'reports'), where('cadence', '==', cadence), orderBy('periodStart', 'desc'), limit(12)), s => setReportRows({ key: reportKey, rows: s.docs.map(d => d.data() as Report) }), fail),
      onSnapshot(query(collection(database, base, 'habits'), limit(200)), s => setHabits(s.docs.filter(d => !d.data().deleted).map(d => ({ id: d.id, revision: d.data().revision, data: d.data().data }))), fail),
      onSnapshot(query(collection(database, base, 'habitPolicies'), limit(200)), s => setPolicies(Object.fromEntries(s.docs.map(d => [d.id, d.data() as Policy]))), fail),
    ];
    return () => stops.forEach(stop => stop());
  }, [base, cadence, reportKey]);
  useEffect(() => {
    setProposals([]); setCommands({});
    if (!database || !report) return;
    const stops = report.proposalIds.map(id => onSnapshot(doc(database!, base, 'proposals', id), s => {
      if (s.exists()) setProposals(p => [...p.filter(x => x.id !== id), s.data() as Proposal]);
    }, fail));
    stops.push(onSnapshot(doc(database, base, 'actionChecks', report.id), s => setChecked(s.data()?.checked ?? []), fail));
    report.proposalIds.forEach(id => stops.push(onSnapshot(doc(database!, base, 'commands', id), s => {
      if (s.exists()) setCommands(c => ({ ...c, [id]: String(s.data().status) }));
    }, fail)));
    return () => stops.forEach(stop => stop());
  }, [base, report?.id, report?.proposalIds.join(',')]);
  async function decide(p: Proposal, decision: 'approved' | 'rejected') {
    if (!database || busy) return;
    setBusy(p.id); setError('');
    try {
      await runTransaction(database, async tx => {
        const ref = doc(database!, base, 'proposals', p.id);
        const current = await tx.get(ref);
        const habit = await tx.get(doc(database!, base, 'habits', p.habitId));
        const value = current.data() as Proposal;
        if (!current.exists() || value.status !== 'pending') throw new Error('La propuesta ya tiene una decisión.');
        if (localDay() >= value.expiresOn) throw new Error('La propuesta venció.');
        if (decision === 'approved' && (!habit.exists() || habit.data()?.deleted || habit.data()?.revision !== value.baseRevision)) throw new Error('El hábito cambió; genera una nueva propuesta.');
        const decidedAt = serverTimestamp();
        tx.set(doc(database!, base, 'decisions', p.id), { proposalId: p.id, decision, decidedBy: uid, decidedAt });
        tx.update(ref, { status: decision });
        if (decision === 'approved') tx.set(doc(database!, base, 'commands', p.id), {
          proposalId: p.id, habitId: value.habitId, localHabitId: value.localHabitId, recordKey: value.recordKey,
          expectedRevision: value.baseRevision, expectedTargetMs: value.fromMinutes * 60000,
          targetDurationMs: value.toMinutes * 60000,
          effectiveFrom: value.effectiveFrom > localDay() ? value.effectiveFrom : addDays(localDay(), 1),
          status: 'queued', createdAt: decidedAt,
        });
      });
    } catch (e) { setError(e instanceof Error && !('code' in e) ? e.message : 'No se confirmó la decisión. Revisa la conexión y los permisos.'); }
    finally { setBusy(''); }
  }
  async function toggle(habit: typeof habits[number]) {
    if (!database) return;
    try {
      // Read the current source from the server, rather than trusting an old UI revision.
      const fresh = await getDoc(doc(database, base, 'habits', habit.id));
      if (!fresh.exists() || fresh.metadata.fromCache) throw new Error('Sin conexión');
      await setDoc(doc(database, base, 'habitPolicies', habit.id), { enabled: !policies[habit.id]?.enabled, trackedFrom: localDay(), targetMs: Number(fresh.data().data.targetDurationMs), baseRevision: fresh.data().revision });
    } catch { fail(); }
  }
  function download() {
    if (!report) return;
    const bundle = { contractsVersion: 1, rulesVersion: report.rulesVersion, goal: 'TrackMaster: revisiones con aprobación humana y servicios gratuitos', period: [report.periodStart, report.periodEnd], decisions: proposals.filter(p => p.status !== 'pending').map(p => ({ kind: 'habit_target_change', decision: p.status, fromMinutes: p.fromMinutes, toMinutes: p.toMinutes })), acceptance: ['No cambios sin aprobación', 'Máximo 60 minutos', 'No enviar contenido privado a IA'] };
    const text = `# Contexto de desarrollo TrackMaster\n\n${JSON.stringify(bundle, null, 2)}\n`;
    const url = URL.createObjectURL(new Blob([text], { type: 'text/markdown' }));
    const a = document.createElement('a'); a.href = url; a.download = `${report.id}-contexto.md`; a.click(); URL.revokeObjectURL(url);
  }
  return <section className="records-panel assistant-review">
    <div className="panel-heading"><div><h2>Tu revisión</h2><p>Propuestas con evidencia. Tú decides los cambios.</p></div><button className="secondary" onClick={() => window.print()}>Imprimir</button></div>
    <Center key={base} scope={base} health={health} reports={reports} report={report} select={setSelected} />
    <button aria-expanded={planningOpen} onClick={() => setPlanningOpen(!planningOpen)}>Balance de planificación</button>
    {planningOpen && <PlanningOverview key={report?.periodEnd ?? 'actual'} uid={uid} dataset={datasetId}
      day={report?.periodEnd ?? localDay()}/>}
    <DigitalContext compact report={report} uid={uid} dataset={datasetId} advice={braveAdvice} />
    {error && <p role="alert" className="error">{error}</p>}
    <div className="filters"><label>Revisión<select value={cadence} onChange={e => { setCadence(e.target.value); setSelected(''); }}><option value="daily">Diaria</option><option value="weekly">Semanal</option><option value="monthly">Mensual</option></select></label><label>Reporte<select value={report?.id ?? ''} onChange={e => setSelected(e.target.value)}>{reports.map(r => <option key={r.id} value={r.id}>{r.periodStart} · {r.phase === 'provisional' ? 'Provisional' : 'Definitivo'}</option>)}</select></label><button className="secondary" disabled={!report} onClick={download}>Exportar contexto</button></div>
    {!report ? <div className="empty"><h3>{error ? 'No se pudieron consultar las revisiones' : !reportsLoaded ? 'Cargando revisiones…' : `Aún no hay revisiones ${cadenceLabel}`}</h3><p>{error ? 'Comprueba la conexión y vuelve a abrir el asistente.' : !reportsLoaded ? 'Consultando los informes guardados.' : 'Puedes seleccionar otra frecuencia para consultar los informes disponibles.'}</p></div> : <>
      <div className="notice">{report.periodStart} — {report.periodEnd} · {report.phase === 'provisional' ? 'Domingo todavía en curso' : 'Período cerrado'} · {report.coverage === 'partial' ? 'Datos parciales' : 'Datos completos'} · {report.narrativeSource === 'template' ? 'Resumen local' : 'Resumen con IA'}</div>
      {report.narrativeSource !== 'template' && report.analysis?.variants[0] && <p><strong>Modelo:</strong> {report.analysis.variants[0].model}</p>}
      <p>{report.summary}</p>
      <button className="secondary" onClick={async()=>{
        if(!/^(daily|weekly|monthly)-\d{4}-\d{2}-\d{2}$/.test(report.id))return;
        try {await navigator.clipboard.writeText('& "C:\\Users\\usu\\Desktop\\habit tracker app\\Escuchar-Informe-Gemini.cmd" '+report.id);setAudioNotice('Comando copiado. Pégalo en PowerShell para generar el audio privado del resumen.');}
        catch {setAudioNotice('No se pudo copiar. Ejecuta Escuchar-Informe-Gemini.cmd con el identificador '+report.id);}
      }}>Copiar comando de audio Gemini</button>
      {audioNotice&&<p aria-live="polite">{audioNotice}</p>}
      {report.comparison && <p>Respecto a {report.comparison.previousPeriod}: enfoque {Math.round(report.comparison.focusSecondsDelta / 60)} min; días de escritura {report.comparison.writingDaysDelta}; cumplimiento {report.comparison.habitRatePointsDelta == null ? 'sin comparación suficiente' : `${report.comparison.habitRatePointsDelta} puntos porcentuales`}.</p>}
      <div className="assistant-metrics"><span>Enfoque: {Math.round(report.metrics.focusSeconds / 60)} min</span><span>Tareas a tiempo: {report.metrics.tasks.completed}/{report.metrics.tasks.planned}</span><span>Diario: {report.metrics.writingDays} días</span></div>
      {Object.entries(report.metrics.money).map(([currency, m]) => <p key={currency}>{currency}: ingresos {formatMinor(m.incomeMinor, currency)} · gastos {formatMinor(m.expenseMinor, currency)} · neto {formatMinor(m.netMinor, currency)}</p>)}
      <ul>{report.actions.map((a, i) => <li key={i}><label><input type="checkbox" checked={checked.includes(i)} onChange={() => {
        if (database) void setDoc(doc(database, base, 'actionChecks', report.id), { checked: checked.includes(i) ? checked.filter(x => x !== i) : [...checked, i] }).catch(fail);
      }} /> {a}</label></li>)}</ul>
      <h3>Hábitos</h3><div className="record-list">{report.evidence.map(e => <div className="record-row" key={e.habitId}><strong>{String(habits.find(h => h.id === e.habitId)?.data.name ?? e.alias)}</strong><span>{e.eligible === 0 ? (e.unknown > 0 ? 'No evaluable: evidencia insuficiente' : 'Sin compromisos en este período') : `${e.completed}/${e.eligible} cumplidos`}{e.unknown > 0 ? ` · ${e.unknown} sin evidencia` : ''}</span></div>)}</div>
      <h3>Propuestas</h3>{!proposals.length && <p>No hay ajustes pendientes para este período.</p>}
      {proposals.map(p => <article className="assistant-proposal" key={p.id}>
        <h4>{String(habits.find(h => h.id === p.habitId)?.data.name ?? p.evidence.alias)}: {p.fromMinutes} → {p.toMinutes} minutos</h4>
        <p>{p.evidence.completed}/{p.evidence.eligible} días cumplidos. Vigencia propuesta: {p.effectiveFrom}.</p>
        <p aria-live="polite">{commands[p.id] === 'applied' ? 'Aplicada' : commands[p.id] === 'conflict' ? 'Conflicto: el hábito cambió' : p.status === 'approved' ? 'Aprobada — pendiente del móvil' : p.status === 'rejected' ? 'Rechazada' : localDay() >= p.expiresOn ? 'Vencida' : 'Pendiente'}</p>
        {p.status === 'pending' && localDay() < p.expiresOn && <div><button className="primary" disabled={Boolean(busy)} onClick={() => void decide(p, 'approved')}>Aprobar</button> <button className="secondary" disabled={Boolean(busy)} onClick={() => void decide(p, 'rejected')}>Rechazar</button></div>}
      </article>)}
    </>}
    <p aria-live="polite">Asistente: {health.status === 'ok' ? 'Última ejecución completada' : health.status === 'running' ? 'Revisión en curso' : health.status === 'error' ? 'La última revisión necesita atención' : report ? 'Informe disponible; estado de ejecución automática sin publicar' : 'Estado de ejecución automática sin publicar'} · Lecturas de la ejecución: {String(health.reads ?? '-')}</p>
    <details><summary>Hábitos con ajustes semanales</summary><p>Activarlos inicia el seguimiento desde hoy. Los datos anteriores sin meta verificable no se tratarán como fallos.</p>{habits.filter(h => ['TIMER', 'STOPWATCH'].includes(String(h.data.progressType))).map(h => <p key={h.id}><button className="secondary" onClick={() => void toggle(h)}>{policies[h.id]?.enabled ? 'Desactivar' : 'Activar'}</button> {String(h.data.name)}</p>)}</details>
  </section>;
}
