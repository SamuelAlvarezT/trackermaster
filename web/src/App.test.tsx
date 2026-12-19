import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import { today } from './model';

const fixture = vi.hoisted(() => ({ dataset: true, progress: false, writes: [] as Record<string, unknown>[],
  requests: [] as Record<string, unknown>[] }));
vi.mock('./firebase', () => ({ auth: {}, database: {}, ownerUid: 'owner', configured: true,
  baseConfigured: true, login: vi.fn(), logout: vi.fn(), discoverOwner: vi.fn() }));
vi.mock('firebase/auth', () => ({ onAuthStateChanged: (_: unknown, callback: (user: unknown) => void) => {
  callback({ uid: 'owner', displayName: 'Mi cuenta', email: 'personal@example.test' }); return () => {};
} }));
vi.mock('firebase/firestore', () => {
  const reference = (_: unknown, ...parts: string[]) => ({ path: parts.join('/') });
  const constraint = (...args: unknown[]) => args;
  return {
    doc: reference, collection: reference, query: (ref: unknown) => ref,
    addDoc: async (_ref: unknown, data: Record<string,unknown>) => fixture.requests.push(data),
    serverTimestamp: () => 'timestamp',
    runTransaction: async (_db: unknown, update: (tx: unknown) => Promise<void>) => update({
      get: async () => ({ data: () => undefined }),
      set: (_ref: unknown, data: Record<string, unknown>) => fixture.writes.push(data),
    }),
    documentId: () => '__name__', limit: constraint, orderBy: constraint, where: constraint, startAfter: constraint,
    onSnapshot: (ref: { path: string }, ...args: unknown[]) => {
      const callback = args.find(a => typeof a === 'function') as (data: unknown) => void;
      if (ref.path.endsWith('/meta/sync')) {
        callback({ data: () => fixture.dataset ? { schemaVersion: 1, datasetId: 'personal',
          lastCompletedAt: { toDate: () => new Date('2026-10-06T12:00:00Z') } } : undefined });
      } else if (ref.path.endsWith('/meta/progress')) {
        callback({ exists: () => fixture.progress, data: () => ({
          pending: 21932, phase: 'uploading', updatedAt: { toDate: () => new Date('2026-10-06T11:58:00Z') },
        }) });
      } else if (ref.path.includes('/plans/')) {
        const docs = ref.path.endsWith('/entries') ? fixture.writes.map((data, index) => ({id: String(index), data: () => data})) : [];
        callback({ docs, docChanges: () => [] });
      } else {
        const kind = ref.path.split('/').at(-1)!;
        const payload = kind === 'tasks' ? { id: '1', title: 'Escribir una página', completed: '0', plannedDate: '2026-12-18', subtasksJson: 'Esquema\u001ffalse' }
          : kind === 'journal_entries' ? { id: '1', title: 'Un buen día', richTextHtml: '<p>Contenido <strong>seguro</strong></p><script>alert(1)</script><img src="https://tracker.test">' }
          : { id: '1', name: 'Leer cada día', currencyCode: 'USD' };
        callback({ docs: [{ id: 'record-one', data: () => ({ schemaVersion: 1, kind, deleted: false,
          eventDay: 20732, data: payload }) }], metadata: { fromCache: false } });
      }
      return () => {};
    },
  };
});

let root: Root;
let container: HTMLDivElement;
beforeEach(() => {
  (globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
  fixture.dataset = true;
  fixture.progress = false;
  fixture.writes = [];
  fixture.requests = [];
  container = document.createElement('div'); document.body.append(container); root = createRoot(container);
});
afterEach(async () => { await act(async () => root.unmount()); container.remove(); });
async function render() { await act(async () => { root.render(<App />); }); }
async function click(element: Element) { await act(async () => { element.dispatchEvent(new MouseEvent('click', { bubbles: true })); }); }
function nav(label: string) { return [...container.querySelectorAll('nav button')].find(b => b.textContent?.includes(label))!; }

describe('read-only dashboard', () => {
  it('edits master task details through the Android request without changing its calendar blocks', async () => {
    await render();
    await click(nav('Agenda'));
    const task = [...container.querySelectorAll('.master-row')].find(row => row.querySelector('strong')?.textContent === 'Escribir una página')!;
    await click([...task.querySelectorAll('button')].find(button => button.textContent === 'Editar')!);
    const dialog = container.querySelector<HTMLFormElement>('form[aria-label="Editar tarea"]')!;
    const priority = dialog.querySelector('select')!;
    await act(async () => {
      priority.value = 'Alta';
      priority.dispatchEvent(new Event('change',{bubbles:true}));
    });
    await act(async () => {
      dialog.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));
    });
    expect(fixture.requests[0]).toMatchObject({action:'edit',activity:'1',status:'queued'});
    expect(JSON.parse(String(fixture.requests[0].title))).toMatchObject({priority:'Alta',due:'2026-12-18'});
    expect(fixture.writes).toHaveLength(0);
  });
  it('previews calendar moves in quarter hours and warns about clashes before saving', async () => {
    fixture.writes = ['Clase','Estudio'].map((title,i) => ({
      title, activity:'', day:today(), kind:'block', start:540+i*60, minutes:45, revision:1,
    }));
    await render();
    await click(nav('Agenda'));
    await click([...container.querySelectorAll('button')].find(b => b.textContent === 'Vista por horas')!);
    const target = container.querySelector('.hourly .chosen .time-track')!;
    const transfer = new Map<string,string>();
    const dataTransfer = {setData:(k:string,v:string) => transfer.set(k,v),getData:(k:string) => transfer.get(k)};
    await act(async () => {
      target.querySelector('.appointment')!.dispatchEvent(Object.assign(new Event('dragstart',{bubbles:true}),{dataTransfer}));
      target.dispatchEvent(Object.assign(new MouseEvent('drop',{bubbles:true,clientY:137}),{dataTransfer}));
    });
    expect(container.querySelector<HTMLInputElement>('form[role=dialog] input[type=time]')?.value).toBe('10:15');
    expect(container.textContent).toContain('Coincide con Estudio');
    await click([...container.querySelectorAll('button')].find(b => b.textContent === 'Cancelar')!);
    expect(fixture.writes).toHaveLength(2);
    expect(fixture.writes[0].start).toBe(540);
  });
  it('selects a step without assigning a time or rewriting the deadline', async () => {
    await render();
    await click(nav('Agenda'));
    const step = [...container.querySelectorAll('.plan-columns article')].find(row => row.textContent?.includes('Esquema'))!;
    expect(step.textContent).toContain('2026-12-18');
    await click([...step.querySelectorAll('button')].find(button => button.textContent === 'Elegir')!);
    await act(async () => { container.querySelector('form[role=dialog]')!.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true})); });
    expect(fixture.writes).toHaveLength(1);
    expect(fixture.writes[0]).toMatchObject({ activity: '1_0', title: '', kind: 'choice', start: -1 });
    expect(fixture.writes[0]).not.toHaveProperty('plannedDate');
  });
  it('reserves time using the selected step and preserves the daily choice', async () => {
    fixture.writes.push({ activity: '1_0', title: '', day: today(), kind: 'choice', minutes: 35, start: -1, revision: 1 });
    await render();
    await click(nav('Agenda'));
    await click([...container.querySelectorAll('button')].find(button => button.textContent === 'Reservar')!);
    await act(async () => { container.querySelector('form[role=dialog]')!.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true})); });
    expect(fixture.writes).toHaveLength(2);
    expect(fixture.writes[0].start).toBe(-1);
    expect(fixture.writes[1]).toMatchObject({ activity: '1_0', kind: 'block', start: 540, minutes: 35 });
    expect(container.textContent).toContain('2026-12-18');
  });
  it('shows the last completed sync and navigates to tasks', async () => {
    await render();
    expect(container.textContent).toContain('Último envío completo');
    expect(container.textContent).toContain('Leer cada día');
    await click(nav('Tareas'));
    expect(container.querySelector('h1')?.textContent).toBe('Tareas');
    expect(container.textContent).toContain('Escribir una página');
    expect(container.textContent).toContain('Solo lectura');
  });
  it('renders journal details without executable or remote content', async () => {
    await render(); await click(nav('Diario')); await click(container.querySelector('.record-row')!);
    const dialog = container.querySelector('[role="dialog"]')!;
    expect(dialog.textContent).toContain('Un buen día');
    expect(dialog.querySelector('.journal-content strong')?.textContent).toBe('seguro');
    expect(dialog.querySelector('script,img')).toBeNull();
    await click(dialog.querySelector('[aria-label="Cerrar detalle"]')!);
    expect(container.querySelector('[role="dialog"]')).toBeNull();
  });
  it('explains initial upload rather than pretending an empty dataset is synchronized', async () => {
    fixture.dataset = false;
    fixture.progress = true;
    await render();
    expect(container.textContent).toContain('Esperando el primer envío completo');
    expect(container.textContent).toContain(`${(21932).toLocaleString('es')} pendientes en el último reporte`);
    expect(container.textContent).toContain('Conecta tu cuenta desde los ajustes de Android');
  });
});
