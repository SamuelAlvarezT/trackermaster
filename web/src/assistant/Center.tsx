import { useEffect, useState, useRef } from 'react';
import { addDays, type Report } from './engine';
import './center.css';

type Meter={history?:{day:string;calls:number;valid:number;tokens:number}[];day:string;cap:number;calls:number;models:Record<string,{calls:number;valid:number;input:number;output:number;ms:number;last:string}>};
type Speech={lang:string;start():void;abort():void;onresult:(e:{results:ArrayLike<ArrayLike<{transcript:string}>>})=>void;onerror:()=>void;onend:()=>void};
type SpeechWindow=Window & { SpeechRecognition?:new()=>Speech;webkitSpeechRecognition?:new()=>Speech };

export function forecast(reports:Report[]) {
  const rows=reports.filter(r=>r.phase==='final').slice(0,6);
  if(rows.length<4 || rows.some((r,i)=>r.coverage!=='complete'||r.cadence!==rows[0].cadence||
    (i>0 && addDays(r.periodEnd,1)!==rows[i-1].periodStart))) return;
  const mins=rows.map(r=>r.metrics.focusSeconds/60);
  const predict=(v:number[])=>v.reduce((s,n,i)=>s+n*(v.length-i),0)/(v.length*(v.length+1)/2);
  return {minutes:Math.round(predict(mins)),periods:mins.length,error:Math.round(Math.abs(predict(mins.slice(1))-mins[0]))};
}
export function answer(q:string,r:Report,rows:Report[]) {
  const text=q.toLowerCase();
  if(/proye|próxim|predic/.test(text)) {
    const f=forecast(rows);
    return f?'Estimación de enfoque para el próximo periodo: '+f.minutes+' min.':'Faltan periodos completos consecutivos.';
  }
  if(/enfoque|focus|concentr/.test(text)) return 'Enfoque registrado: '+Math.round(r.metrics.focusSeconds/60)+' min.';
  if(/tarea/.test(text)) return 'Tareas a tiempo: '+r.metrics.tasks.completed+' de '+r.metrics.tasks.planned+'.';
  if(/acci|recom|suger/.test(text)) return r.actions.join(' ')||'No hay acciones sugeridas.';
  if(/hábito|habito/.test(text)) {
    const eligible=r.evidence.reduce((n,e)=>n+e.eligible,0), unknown=r.evidence.reduce((n,e)=>n+e.unknown,0);
    return (eligible ? 'Compromisos evaluables cumplidos: '+r.evidence.reduce((n,e)=>n+e.completed,0)+' de '+eligible+'.' : 'No hay compromisos de hábitos evaluables en este período.')+(unknown ? ` ${unknown} sin evidencia suficiente, excluidos del cálculo.` : '');
  }
  if(/resum|informe/.test(text)) return r.summary;
  return 'Pregunta por tareas, hábitos, enfoque, proyección, resumen o recomendaciones.';
}
export function followUp(question:string,topic:string,r:Report,rows:Report[]) {
  const previous=/anterior|pasad[ao]/i.test(question);
  const current=/tarea|hábito|habito|enfoque|focus|concentr|resum|informe|acci|recom|suger|proye|próxim|predic/i.test(question)?question:topic;
  const target=previous?rows.find(row=>addDays(row.periodEnd,1)===r.periodStart):r;
  if(!target) return {topic:current,text:'No hay un informe del periodo anterior en esta vista.'};
  const prefix=target.periodStart+(target.coverage==='partial'?' · parcial':'')+' · ';
  return {topic:current,text:prefix+answer(current,target,rows)};
}
export function Center({scope,health,reports,report,select}:{scope:string;health:Record<string,unknown>;reports:Report[];report?:Report;select:(id:string)=>void}) {
  const meter=health.meter as Meter|undefined;
  const prediction=forecast(reports);
  const [question,setQuestion]=useState(''),[reply,setReply]=useState('');
  const topic=useRef('');
  const [turns,setTurns]=useState<{question:string;text:string}[]>([]);
  const [votes,setVotes]=useState<Record<string,string>>({});
  const [notify,setNotify]=useState(false);
  const [message,setMessage]=useState('');
  const mic=useRef<Speech|null>(null);
  const [listening,setListening]=useState(false);
  const w=window as SpeechWindow;
  const Recognition=w.SpeechRecognition??w.webkitSpeechRecognition;
  const voteKey='tm:ratings:'+scope+':'+report?.id;
  useEffect(()=>{
    try { setVotes(JSON.parse(localStorage.getItem(voteKey)??'{}')); } catch { setVotes({}); }
    setQuestion(''); setReply(''); setListening(false); setTurns([]); topic.current='';
    return ()=>{mic.current?.abort();mic.current=null;};
  },[voteKey]);
  useEffect(()=>{
    if(!notify || !('Notification' in window) || Notification.permission!=='granted') return;
    const latest=reports.find(r=>r.phase==='final'&&r.coverage==='complete');
    if(!latest) return;
    const key='tm:notice:'+scope+':'+latest.cadence;
    try {
      if(localStorage.getItem(key)===latest.id) return;
      new Notification('TrackMaster',{body:'Tienes una revisión completa disponible.',tag:'tm-review'});
      localStorage.setItem(key,latest.id);
    } catch {setMessage('Este navegador no admite avisos de escritorio.');setNotify(false);}
  },[reports,notify,scope]);
  function ask(value:string) {
    if(!report||!value.trim()) return;
    const result=followUp(value,topic.current,report,reports);
    topic.current=result.topic;
    setTurns(old=>[...old.slice(-4),{question:value,text:result.text}]);
    setQuestion('');setReply('');
  }
  function listen() {
    if(!Recognition || listening) return;
    try {
      const voice=mic.current=new Recognition();
      voice.lang='es-CO';
      voice.onresult=e=>{if(mic.current===voice) ask(e.results[0][0].transcript);};
      voice.onerror=()=>setReply('No pude reconocer la pregunta. Puedes escribirla.');
      voice.onend=()=>setListening(false);
      voice.start(); setListening(true);
    } catch { setReply('El micrófono no está disponible.'); }
  }
  return <section className="tm-center" aria-label="Centro de IA">
    <div className="tm-row"><h3>Centro de IA</h3>
      {'Notification' in window && <button className="secondary" onClick={async()=>{
        if(notify) {setNotify(false);setMessage('');return;}
        try { const ok=await Notification.requestPermission()==='granted';setNotify(ok);
          setMessage(ok?'Avisos activos mientras este panel esté abierto.':'Permiso de avisos denegado.');
        } catch {setMessage('No se pudieron activar los avisos.');}
      }}>{notify?'Desactivar avisos':'Avisar al cerrar un periodo'}</button>}
    </div>
    {message && <small role="status">{message}</small>}
    {meter?<><div className="tm-row"><strong>{meter.calls} de {meter.cap} solicitudes</strong><small>Agente · {meter.day} · Pacífico</small></div>
      <progress value={meter.calls} max={meter.cap||1}/>
      {Object.entries(meter.models).map(([name,m])=><div className="tm-stat" key={name}><strong>{name}</strong>
        <span>{m.valid}/{m.calls} respuestas válidas · {m.last}</span>
        <span>{m.input} entrada · {m.output} salida (tokens informados)</span><span>{Math.round(m.ms/m.calls)} ms de media</span></div>)}
      {Boolean(meter.history?.length)&&<details><summary>Actividad anterior · últimos 30 días</summary>
        {meter.history?.slice().reverse().map(d=><div className="tm-row" key={d.day}><strong>{d.day}</strong><span>{d.valid}/{d.calls} válidas · {d.tokens} tokens</span></div>)}
      </details>}
      <small>Instantánea del contador del agente, no saldo global de Google. El teléfono lleva su propio contador. Los intentos fallidos también cuentan; una respuesta válida pasó los controles de formato.</small></>:
      <p>Contador del agente aún no sincronizado con la web. Las ejecuciones manuales pueden haber consumido cuota; consulta el contador local o el estado de uso del proveedor.</p>}
    <div className="tm-stat"><strong>Previsión de enfoque · próximo periodo</strong>
      {prediction?<span>{prediction.minutes} min · media ponderada de {prediction.periods} periodos. Error al estimar el último periodo: {prediction.error} min.</span>:
        <span>Se necesitan al menos cuatro periodos consecutivos con datos completos y definitivos.</span>}</div>
    {report && <>
      {report.analysis?.variants.map(v=><details key={v.model}><summary>{v.model} · {votes[v.model]??'Evaluar respuesta'}</summary>
        <p>{v.summary}</p><ul>{v.actions.map(a=><li key={a}>{a}</li>)}</ul>
        {['Útil','Mejorable'].map(label=><button key={label} className="secondary" aria-pressed={votes[v.model]===label}
          onClick={()=>{const next={...votes,[v.model]:label};setVotes(next);try{localStorage.setItem(voteKey,JSON.stringify(next));}catch{setMessage('Valoración solo para esta sesión.');}}}>{label}</button>)}
        <small> Valoración en este navegador</small></details>)}
      {report.analysis?.audit && <p><strong>Revisión del agente · </strong>{report.analysis.audit}</p>}
      {report.analysis?.related.map(e=><button className="secondary" key={e.id} disabled={!reports.some(r=>r.id===e.id)} onClick={()=>select(e.id)}>Periodo similar · {e.id}</button>)}
      <form onSubmit={e=>{e.preventDefault();ask(question);}}>
        <label htmlFor="tm-ask">Consulta el informe seleccionado</label>
        <div className="tm-row"><input id="tm-ask" placeholder="¿Cuánto tiempo dediqué a Focus?" value={question} onChange={e=>setQuestion(e.target.value)}/>
        <button className="primary">Consultar</button>
        {Recognition && <button className="secondary" type="button" onClick={listen} disabled={listening}>{listening?'Escuchando…':'Dictar'}</button>}</div>
        <small>Consultas locales sobre hábitos, tareas y enfoque. El dictado puede enviar audio al servicio del navegador.</small>
        <div role="log" aria-live="polite">{turns.map((turn,i)=><div className="tm-stat" key={i}>
          <strong>{turn.question}</strong><span>{turn.text}</span>
        </div>)}</div>
        {turns.length>0 && <div className="tm-row"><button type="button" className="secondary" onClick={()=>ask('¿Y el periodo anterior?')}>Consultar periodo anterior</button>
          <button type="button" className="secondary" onClick={()=>{setTurns([]);topic.current='';setReply('');}}>Limpiar conversación</button></div>}
        <p aria-live="polite">{reply}</p>
      </form>
    </>}
  </section>;
}
