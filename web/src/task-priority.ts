// Pure recommendation engine. No Firebase, network, storage or task mutation.
import { agendaCapacity } from './daily-agenda';

export type TaskFacts={done:boolean;due:string;priority:string;estimate:number|null};
export type PriorityTask=TaskFacts&{id:string;title:string;impact?:number|null;importance?:number|null};
export type Timing='overdue'|'today'|'future'|'unscheduled'|'unknown';
export type DecisionChoice='urgent'|'scheduled'|'completed'|'unplanned'|'unknown';
type Block={activity:string;start:number;minutes:number};
type Choice={activity:string;minutes:number};

function validDay(value:unknown):value is string {
  return typeof value==='string'&&/^\d{4}-\d{2}-\d{2}$/.test(value)&&Number.isFinite(Date.parse(value+'T00:00Z'))&&new Date(value+'T00:00Z').toISOString().slice(0,10)===value;
}
function estimate(value:unknown):number|null {return typeof value==='number'&&Number.isSafeInteger(value)&&value>0&&value<=1440?value:null;}
export function timingFor(due:unknown,day:string):Timing {
  if(!validDay(day))return 'unknown';
  if(due===''||due===null||due===undefined)return 'unscheduled';
  if(!validDay(due))return 'unknown';
  return due<day?'overdue':due===day?'today':'future';
}
export function taskDecisionFacts(t:TaskFacts,day:string) {
  // Only enumerated fields cross a future Decision API boundary. No dates,
  // IDs, titles, categories, notes or arbitrary input can enter this object.
  return {done:t.done===true,timing:timingFor(t.due,day)};
}
export function classifyTask(t:TaskFacts,day:string):DecisionChoice {
  const f=taskDecisionFacts(t,day);
  return f.done?'completed':f.timing==='overdue'||f.timing==='today'?'urgent':f.timing==='future'?'scheduled':f.timing==='unscheduled'?'unplanned':'unknown';
}
export function decisionRequestForFacts(model:'gemini-decision-2'|'gemini-decision-1',facts:ReturnType<typeof taskDecisionFacts>) {
  if(!['gemini-decision-2','gemini-decision-1'].includes(model)||typeof facts.done!=='boolean'||!['overdue','today','future','unscheduled','unknown'].includes(facts.timing))throw Error('invalid-task-facts');
  return {model,input:JSON.stringify({done:facts.done,timing:facts.timing}),questions:{priority:{type:'choice',instructions:'Clasifica exclusivamente según los campos. Si done es true elige completed; si es false, usa timing.',criteria:{urgent:'Pendiente y fecha vencida o de hoy (overdue o today).',scheduled:'Pendiente con fecha futura (future).',completed:'done es true.',unplanned:'Pendiente sin fecha (unscheduled).',unknown:'Pendiente con fecha desconocida o inválida (unknown).'}}}};
}
export function readDecisionChoice(value:unknown):{choice:DecisionChoice;confidence:number}|null {
  const a=(value as {answers?:{priority?:{type?:unknown;choice?:unknown;confidence?:unknown}}}|null)?.answers?.priority;
  if(a?.type!=='choice'||typeof a.choice!=='string'||!['urgent','scheduled','completed','unplanned','unknown'].includes(a.choice)||typeof a.confidence!=='number'||!Number.isFinite(a.confidence)||a.confidence<0||a.confidence>1)return null;
  return {choice:a.choice as DecisionChoice,confidence:a.confidence};
}
export function reconcileDecision(t:TaskFacts,day:string,response:unknown) {
  const local=classifyTask(t,day),remote=readDecisionChoice(response);
  // External classification is advisory, never a reason to override a
  // known calendar fact. Low-confidence/disagreeing results stay local.
  return {classification:local,confirmedByModel:!!remote&&remote.confidence>=.8&&remote.choice===local};
}

const priorityWeight=(p:string)=>p==='Alta'?3:p==='Media'?2:p==='Baja'?1:0;
const root=(id:string)=>id.split('_')[0];
const timingRank:Record<Timing,number>={overdue:0,today:1,future:2,unscheduled:3,unknown:4};
const reasons:Record<Timing,string>={overdue:'Vencida',today:'Entrega en este día',future:'Entrega futura',unscheduled:'Sin fecha',unknown:'Fecha no verificable'};

export function recommendationPlan<T extends PriorityTask>(tasks:readonly T[],day:string,blocks:readonly Block[],choices:readonly Choice[],hours:readonly [number,number],limitMinutes?:number) {
  const scheduled=new Set([...blocks,...choices].map(x=>root(x.activity)).filter(Boolean));
  const free=agendaCapacity(choices,blocks,hours)?.free ?? 0;
  const capacity=limitMinutes===undefined?free:Math.min(free,Math.max(0,estimate(limitMinutes)??0));
  const seen=new Set<string>();
  const candidates=tasks.filter(t=>!t.done&&Boolean(t.id)&&t.id===root(t.id)&&!scheduled.has(t.id)&&!seen.has(t.id)&&(seen.add(t.id),true))
    .map(task=>({task,timing:timingFor(task.due,day),classification:classifyTask(task,day),minutes:estimate(task.estimate)}))
    .sort((a,b)=>timingRank[a.timing]-timingRank[b.timing]
      || (b.task.impact ?? 0) - (a.task.impact ?? 0)
      || (b.task.importance ?? 0) - (a.task.importance ?? 0)
      || priorityWeight(b.task.priority)-priorityWeight(a.task.priority)
      || (a.task.due||'9999').localeCompare(b.task.due||'9999')
      || (a.minutes ?? Infinity) - (b.minutes ?? Infinity)
      || a.task.id.localeCompare(b.task.id));
  let remaining=capacity;
  const recommendations=candidates.map(c=>{const fits=c.minutes!==null&&c.minutes<=remaining&&c.timing!=='unknown';if(fits)remaining-=c.minutes!;return {...c,reason:reasons[c.timing],suggested:fits};});
  return {capacity,planned:capacity-remaining,remaining,recommendations};
}
