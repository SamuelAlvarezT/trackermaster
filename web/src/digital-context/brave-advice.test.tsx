// @vitest-environment-options {"url":"http://localhost:5173"}
import { mkdtempSync, readFileSync, rmdirSync, unlinkSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { runBraveAdvice } from '../../agent/brave-advice';
import { buildReport } from '../assistant/engine';
import { useBraveAdvice } from './BraveAdvice';
import { DigitalContext } from './DigitalContext';
import { BRAVE_ADVICE_PATH, makeBraveAdviceContext } from './brave-advice';

vi.mock('../firebase', () => ({ database: null }));

const summary = {
  at: Date.parse('2026-12-31T13:00:00Z'), tabs: 15, grouped: 3, duplicateTabs: 2, inactive: 4, groupable: 2,
  bookmarks: 28, duplicateBookmarks: 2, sortableFolders: 1, projects: [{ name: 'Aprendizaje', count: 4 }],
};
const report = buildReport({ cadence: 'daily', start: '2026-12-30', end: '2026-12-30', cutoff: '2026-12-30', fresh: true,
  habits: [], logs: [], policies: {}, tasks: [], sessions: [], accounts: [], transactions: [], journal: [] }).report;
report.summary = 'Resumen privado de prueba';

afterEach(() => vi.unstubAllGlobals());

describe('Brave advice', () => {
  it('consults Gemini by default after each confirmed organization and shares the result with the Assistant', async () => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    const requests: Record<string, unknown>[] = [];
    vi.stubGlobal('fetch', vi.fn(async (url: string, init: RequestInit) => {
      if (url !== BRAVE_ADVICE_PATH) return new Response(null, { status: 404 });
      requests.push(JSON.parse(init.body as string));
      return Response.json({ status: 'ok', model: 'gemini-test', summary: 'Retoma tu curso.', actions: ['Reserva unos minutos.'] });
    }));
    let confirmed = false;
    function extension(event: Event) {
      const { id, command } = JSON.parse((event as CustomEvent).detail);
      const response = command === 'organize' && !confirmed ? { error: 'Operación cancelada.' } : {
        history: [summary],
        ...(command === 'organize' ? { tabs: [{ title: 'Curso de TypeScript', url: 'https://example.org/curso?token=fixture#privado' }] } : {}),
      };
      document.dispatchEvent(new CustomEvent('trackmaster-context-response', { detail: JSON.stringify({ id, ...response }) }));
    }
    function Workspace({ compact }: { compact: boolean }) {
      const advice = useBraveAdvice('owner/dataset');
      return <DigitalContext key={String(compact)} compact={compact} report={report} advice={advice} />;
    }
    const container = document.createElement('div');
    document.body.append(container);
    const root = createRoot(container);
    document.addEventListener('trackmaster-context-request', extension);
    try {
      await act(async () => root.render(<Workspace compact={false} />));
      const organize = () => [...container.querySelectorAll('button')].find(button => button.textContent === 'Organizar Brave')!.click();
      await act(async () => organize());
      expect(requests).toHaveLength(0);
      confirmed = true;
      await act(async () => organize());
      await act(async () => organize());
      expect(requests).toHaveLength(2);
      expect(requests[0]).toMatchObject({ organized: true, reportText: report.summary,
        report: { braveSnapshot: 'after' }, brave: { tabs: 15 },
        tabs: [{ title: 'Curso de TypeScript', url: 'https://example.org/curso' }] });
      await act(async () => root.render(<Workspace compact />));
      expect(container.textContent).toContain('Retoma tu curso.');
    } finally {
      document.removeEventListener('trackmaster-context-request', extension);
      await act(async () => root.unmount());
      container.remove();
    }
  });

  it('sends the intended context to Gemini once and charges the existing quota', async () => {
    const directory = mkdtempSync(join(tmpdir(), 'trackmaster-brave-advice-'));
    const meter = join(directory, 'meter.json');
    const fetcher = vi.fn(async () => Response.json({ candidates: [{ content: { parts: [{ text: JSON.stringify({
      summary: 'Retoma TypeScript.', actions: ['Reabre el curso 2 durante diez minutos.'],
    }) }] } }] }));
    vi.stubGlobal('fetch', fetcher);
    try {
      const data = { ...makeBraveAdviceContext(summary, report), organized: true,
        tabs: [{ title: 'Curso 2', url: 'https://example.org/curso?token=fixture' }], reportText: report.summary,
        note: 'Céntrate en el curso primero.', unrelatedText: 'Dato que no se incluyó' };
      const config = { allowGeminiReports: true, dailyLimit: 1 };
      const key = () => 'synthetic-gemini-key-for-test';
      const result = await runBraveAdvice(directory, config, JSON.stringify(data), key);
      expect(result).toMatchObject({ status: 'ok', model: 'gemini-3.5-flash-lite' });
      expect(JSON.parse(readFileSync(meter, 'utf8')).calls).toBe(1);
      const call = fetcher.mock.calls[0] as unknown as [string, RequestInit];
      const prompt = JSON.parse(call[1].body as string).contents[0].parts[0].text;
      expect(prompt).toContain(report.summary);
      expect(prompt).toContain(data.note);
      expect(prompt).toContain('https://example.org/curso');
      expect(prompt).not.toMatch(/token=fixture|Dato que no se incluyó/);
      expect(await runBraveAdvice(directory, config, JSON.stringify(data), key)).toEqual({ status: 'quota' });
      expect(fetcher).toHaveBeenCalledTimes(1);
    } finally {
      if (existsSync(meter)) unlinkSync(meter);
      rmdirSync(directory);
    }
  });
});
