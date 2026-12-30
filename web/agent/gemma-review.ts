import { memoryPayload } from './semantic-memory.ts';
import type { Report } from '../src/assistant/engine.ts';

export const GEMMA_CONTRACT=2;
type Facts={tasks:{planned:number;completed:number;missed:number};habits:{completed:number;eligible:number};focusMinutes:number};
const actions={tasks:'Revisa las tareas que no se completaron a tiempo.',habits:'Revisa los compromisos de hábitos pendientes.',focus:'Reserva un bloque de enfoque para tu próxima prioridad.'};
type Priority=keyof typeof actions;
export const syntheticGemmaFacts:Facts={tasks:{planned:5,completed:3,missed:2},habits:{completed:2,eligible:4},focusMinutes:0};
export function gemmaFacts(r:Report):Facts|null {
  const payload=memoryPayload(r);
  if(!payload||r.cadence!=='daily')return null;
  const {tasks,habits,focusMinutes}=JSON.parse(payload);
  return {tasks,habits,focusMinutes};
}
export function gemmaRequest(model:string,f:Facts) {
  const prompt='Analiza solo estos totales. Calcula tareas no completadas a tiempo (tasksRemaining=planned-completed), hábitos pendientes (habitsRemaining=eligible-completed). Ordena por tu prioridad las claves tasks si tasksRemaining>0, habits si habitsRemaining>0 y focus si focusMinutes=0. Incluye exactamente las claves aplicables, sin duplicar. Devuelve únicamente JSON con tasksRemaining, habitsRemaining y priorities (lista de claves). Datos: '+JSON.stringify(f);
  return {endpoint:'models/'+model+':generateContent',body:{contents:[{parts:[{text:prompt}]}],generationConfig:{maxOutputTokens:256}}};
}
export function parseGemmaReview(x:any,f:Facts) {
  const parts=x.candidates?.[0]?.content?.parts;
  const raw=x.output_text??x.response??parts?.filter((p:any)=>!p.thought).map((p:any)=>p.text).join('');
  if(typeof raw!=='string'||raw.length>2000)throw Error('invalid');
  const a=JSON.parse(raw.trim().replace(/^\x60{3}(?:json)?\s*|\s*\x60{3}$/g,''));
  const remaining=f.tasks.planned-f.tasks.completed, habits=f.habits.eligible-f.habits.completed;
  const expected:Priority[]=[];
  if(remaining>0)expected.push('tasks');if(habits>0)expected.push('habits');if(f.focusMinutes===0)expected.push('focus');
  if(!a||Object.keys(a).length!==3||a.tasksRemaining!==remaining||a.habitsRemaining!==habits||!Array.isArray(a.priorities)||a.priorities.length!==expected.length||new Set(a.priorities).size!==expected.length||!a.priorities.every((k:Priority)=>expected.includes(k)))throw Error('invalid');
  return {summary:`Totales verificados: ${f.tasks.completed} de ${f.tasks.planned} tareas a tiempo; ${f.habits.completed} de ${f.habits.eligible} compromisos de hábitos; ${f.focusMinutes} minutos de enfoque.`,actions:a.priorities.map((k:Priority)=>actions[k]) as string[]};
}
