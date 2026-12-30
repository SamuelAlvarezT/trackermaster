import { describe, expect, it, vi } from 'vitest';
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { classifyTask,decisionRequestForFacts,recommendationPlan,reconcileDecision,taskDecisionFacts,timingFor,type PriorityTask } from './task-priority';
import { TaskPriorityPanel } from './TaskPriorityPanel';
const day='2026-12-26';
const task=(id:string,due:string,minutes:number|null=30,priority='Media',done=false):PriorityTask=>({id,title:'Tarea '+id,due,estimate:minutes,priority,done});
describe('local task recommendations',()=>{
  it('distinguishes late, today, future, undated, malformed and completed',()=>{
    expect(['2026-12-25',day,'2027-01-01','','2026-02-31'].map(d=>classifyTask(task('1',d),day))).toEqual(['urgent','urgent','scheduled','unplanned','unknown']);
    expect(classifyTask(task('2','2026-12-25',30,'Alta',true),day)).toBe('completed');expect(timingFor(day,'bad')).toBe('unknown');
  });
  it('orders deadlines, manual priority, excludes completed/subtasks/scheduled work and stays within capacity',()=>{
    const tasks=[task('1','2026-12-25',30,'Alta'),task('2',day,20,'Alta'),task('3',day,50,'Baja'),task('4','2027-01-01',25),task('5',day,10,'Alta',true),task('1_0',day,15),task('6',day,10),task('7','',null),task('8','bad',5)];
    const before=JSON.stringify(tasks);
    const plan=recommendationPlan(tasks,day,[{activity:'6',start:480,minutes:40},{activity:'',start:500,minutes:30}],[{activity:'9',minutes:15}],[480,600],90);
    expect(plan.capacity).toBe(55);expect(plan.planned).toBe(50);expect(plan.remaining).toBe(5);
    expect(plan.recommendations.map(x=>x.task.id)).toEqual(['1','2','3','4','7','8']);expect(plan.recommendations.filter(r=>r.suggested).map(r=>r.task.id)).toEqual(['1','2']);expect(JSON.stringify(tasks)).toBe(before);
  });
  it('counts occupied overlaps once, avoids duplicate choices, and never recommends a duration that is unknown',()=>{
    const plan=recommendationPlan([task('1',day,null),task('2',day,20),task('3',day,45),task('3_0',day,20) ],day,[{activity:'3_0',start:480,minutes:30},{activity:'',start:495,minutes:30}],[{activity:'3_0',minutes:30}],[480,540],90);
    expect(plan.capacity).toBe(0);expect(plan.planned).toBe(0);expect(plan.recommendations.map(r=>r.task.id)).toEqual(['2','1']);
    expect(recommendationPlan([task('1',day,5)],day,[],[],[600,480],90).planned).toBe(0);
  });
  it('considers impact and importance within the same urgency and capacity',()=>{
    const tasks=[{...task('1',day,25,'Alta'),impact:3,importance:5},
      {...task('2',day,20),impact:5,importance:2},{...task('3',day,35),impact:5,importance:4}];
    const result=recommendationPlan(tasks,day,[],[],[480,535]);
    expect(result.recommendations.filter(entry => entry.suggested).map(entry => entry.task.id)).toEqual(['3','2']);
  });
  it('constructs the future Decision request with only two enumerated facts and keeps local evidence authoritative',()=>{
    const t={...task('PRIVATE-ID','2026-12-25',120,'Alta'),title:'PRIVATE-TITLE',note:'PRIVATE-NOTE'};
    const payload=decisionRequestForFacts('gemini-decision-2',taskDecisionFacts(t,day));expect(JSON.parse(payload.input)).toEqual({done:false,timing:'overdue'});expect(JSON.stringify(payload)).not.toMatch(/PRIVATE|2026-12-25/);
    expect(reconcileDecision(t,day,{answers:{priority:{type:'choice',choice:'scheduled',confidence:.99}}})).toEqual({classification:'urgent',confirmedByModel:false});
    expect(reconcileDecision(t,day,{answers:{priority:{type:'choice',choice:'urgent',confidence:.9}}})).toEqual({classification:'urgent',confirmedByModel:true});
  });
  it('renders a user-controlled shortlist and only invokes the review callback on a user click',async()=>{
    (globalThis as {IS_REACT_ACT_ENVIRONMENT?:boolean}).IS_REACT_ACT_ENVIRONMENT=true;
    const container=document.createElement('div');document.body.append(container);const root=createRoot(container);const choose=vi.fn();
    try{
      await act(async()=>root.render(<TaskPriorityPanel tasks={[task('1',day,30),task('2',day,30)]} day={day} blocks={[]} choices={[]} hours={[480,600]} onChoose={choose}/>));
      expect(container.textContent).toContain('60 / 90 min sugeridos');expect(choose).not.toHaveBeenCalled();
      const select=container.querySelector('select')!;await act(async()=>{select.value='30';select.dispatchEvent(new Event('change',{bubbles:true}));});
      expect(container.textContent).toContain('30 / 30 min sugeridos');
      const buttons=[...container.querySelectorAll('button')].filter(b=>b.textContent==='Revisar para el día');expect(buttons).toHaveLength(1);
      await act(async()=>buttons[0].click());expect(choose).toHaveBeenCalledWith(expect.objectContaining({id:'1'}),30);
    } finally {await act(async()=>root.unmount());container.remove();}
  });
});
