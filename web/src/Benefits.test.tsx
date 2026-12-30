import {act} from 'react';
import {createRoot} from 'react-dom/client';
import {it,expect,vi} from 'vitest';
import {Benefits} from './Benefits';
vi.mock('./firebase',()=>({database:null}));
it('shows changes only once per month and keeps the report readable',async()=>{
  Object.assign(globalThis,{IS_REACT_ACT_ENVIRONMENT:true});
  const host=document.createElement('div');
  const root=createRoot(host);
  const render=async(month:string)=>act(()=>root.render(<Benefits uid="demo" data={{
    date:'2026-12-24',offers:[['Pack','Recurso','Prueba','https://education.github.com/pack']],
    reports:month?[{month,plus:['Más crédito'],minus:['Menos tiempo']}]:[]
  }} key={month}/>));
  await render('');
  expect(host.querySelector('summary')?.textContent).not.toContain('Nuevo informe');
  await render('2027-01');
  const details=host.querySelector('details')!;
  expect(details.textContent).toContain('Nuevo informe');
  await act(async()=>{ details.open=true; details.dispatchEvent(new Event('toggle')); });
  expect(details.textContent).not.toContain('Nuevo informe');
  expect(details.textContent).toContain('Más crédito');
  expect(details.textContent).toContain('Menos tiempo');
  await render('2027-02');
  expect(host.textContent).toContain('Nuevo informe');
  await act(()=>root.unmount());
});
