import { useState } from 'react';
import { recommendationPlan, type PriorityTask } from './task-priority';

export function TaskPriorityPanel<T extends PriorityTask>({tasks,day,blocks,choices,hours,onChoose}:{tasks:readonly T[];day:string;blocks:readonly {activity:string;start:number;minutes:number}[];choices:readonly {activity:string;minutes:number}[];hours:readonly [number,number];onChoose:(task:T,minutes:number)=>void}) {
  const [budget,setBudget]=useState(90);
  const [expanded,setExpanded]=useState(false);
  const plan=recommendationPlan(tasks,day,blocks,choices,hours,budget);
  const chosen=plan.recommendations.filter(r=>r.suggested);
  const ordered=[...plan.recommendations.filter(r=>r.classification==='urgent'),...chosen.filter(r=>r.classification!=='urgent'),...plan.recommendations.filter(r=>r.classification!=='urgent'&&!r.suggested)];
  const visible=expanded?ordered:ordered.slice(0,6);
  return <section className="task-priority-panel" aria-label="Recomendaciones de prioridades">
    <div className="task-priority-heading"><div><h2>Qué priorizar</h2><p>Recomendación local para {day}. Respeta tus fechas y prioridades; no envía datos a Gemini.</p></div>
      <label>Minutos disponibles para nuevas tareas<select value={budget} onChange={e=>setBudget(Number(e.target.value))}>{[15,30,45,60,90,120,180,240].map(n=><option key={n} value={n}>{n} min</option>)}</select></label></div>
    <div className="task-priority-stats"><strong>{plan.recommendations.filter(r=>r.classification==='urgent').length} urgentes</strong><span>{plan.planned} / {plan.capacity} min sugeridos</span><span>{plan.remaining} min libres del presupuesto</span></div>
    {plan.capacity>0&&<progress max={plan.capacity} value={plan.planned} aria-label="Minutos sugeridos"/>}
    {!visible.length?<p>No hay tareas pendientes sin planificar para esta selección.</p>:<ul>{visible.map(r=><li key={r.task.id}>
      <div><strong>{r.task.title}</strong><small>{r.reason}{r.task.priority?' · '+r.task.priority:''}{r.minutes===null?' · Sin estimación':` · ${r.minutes} min`}</small></div>
      <div>{r.suggested&&r.minutes!==null?<button type="button" onClick={()=>onChoose(r.task,r.minutes!)}>Revisar para el día</button>:<small>{r.minutes===null?'Estimar primero':r.timing==='unknown'?'Verificar fecha':'Fuera del presupuesto'}</small>}</div>
    </li>)}</ul>}
    {ordered.length>6&&<button type="button" aria-expanded={expanded} onClick={()=>setExpanded(!expanded)}>{expanded?'Mostrar menos':`Ver ${ordered.length} recomendaciones`}</button>}
    <small>Las sugerencias no reservan horarios. Solo se guardan si eliges una actividad y confirmas el cambio.</small>
  </section>;
}
