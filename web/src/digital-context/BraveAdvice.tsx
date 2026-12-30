import { useEffect, useRef, useState } from 'react';
import type { Report } from '../assistant/engine';
import {
  BRAVE_ADVICE_MAX_TABS, BRAVE_ADVICE_NOTE_LIMIT, BRAVE_ADVICE_PATH, BRAVE_ADVICE_REPORT_TEXT_LIMIT,
  braveAdviceTab, makeBraveAdviceContext, type BraveAdviceResult, type BraveAdviceTab, type BraveSummary,
} from './brave-advice';

const messages: Record<Exclude<BraveAdviceResult['status'], 'ok'>, string> = {
  busy: 'El agente de TrackMaster está ocupado. Inténtalo cuando termine la revisión.',
  disabled: 'Gemini está desactivado en la configuración del agente de TrackMaster.',
  quota: 'Se alcanzó el límite de Gemini. Puedes seguir usando las sugerencias locales.',
  credentials: 'TrackMaster no pudo usar la clave de Gemini configurada en este PC.',
  unavailable: 'No se pudo obtener una respuesta de Gemini. Comprueba la conexión y el lanzador de TrackMaster PC.',
  invalid: 'No se pudo preparar el contexto para Gemini. Actualiza el análisis de Brave y vuelve a intentarlo.',
};

type Source = { summary: BraveSummary; report?: Report; tabs?: BraveAdviceTab[]; organized?: true };
type Outcome = { scope: string; result: BraveAdviceResult; tabCount?: number; reportIncluded: boolean; organized: boolean };

export function useBraveAdvice(scope: string) {
  const request = useRef<{ scope: string; controller: AbortController }>(null);
  const [pending, setPending] = useState<{ scope: string; controller: AbortController }>();
  const [outcome, setOutcome] = useState<Outcome>();
  const [draft, setDraft] = useState({ scope: '', text: '' });
  const note = draft.scope === scope ? draft.text : '';

  useEffect(() => () => {
    if (request.current?.scope !== scope) return;
    request.current.controller.abort();
    request.current = null;
  }, [scope]);

  async function consult(source: () => Promise<Source | undefined>) {
    if (!scope || request.current) return;
    const controller = new AbortController();
    const active = { scope, controller };
    request.current = active;
    setPending(active);
    let sent: Omit<Outcome, 'result'> = { scope, reportIncluded: false, organized: false };
    try {
      const data = await source();
      if (!data || controller.signal.aborted) return;
      const tabs = data.tabs?.slice(0, BRAVE_ADVICE_MAX_TABS).map(braveAdviceTab)
        .filter((tab): tab is BraveAdviceTab => Boolean(tab));
      const reportText = data.report?.summary?.trim().slice(0, BRAVE_ADVICE_REPORT_TEXT_LIMIT);
      sent = { scope, tabCount: tabs?.length, reportIncluded: Boolean(data.report), organized: data.organized === true };
      const response = await fetch(BRAVE_ADVICE_PATH, {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, signal: controller.signal,
        body: JSON.stringify({
          ...makeBraveAdviceContext(data.summary, data.report), tabs, reportText,
          note: note.trim() || undefined, organized: data.organized,
        }),
      });
      const result: BraveAdviceResult = response.ok ? await response.json() : {
        status: response.status === 400 || response.status === 413 ? 'invalid' : 'unavailable',
      };
      if (!controller.signal.aborted) setOutcome({ ...sent, result });
    } catch {
      if (!controller.signal.aborted) setOutcome({ ...sent, result: { status: 'unavailable' } });
    } finally {
      if (request.current?.controller === controller) {
        request.current = null;
        setPending(undefined);
      }
    }
  }

  return {
    pending: pending?.scope === scope && !pending.controller.signal.aborted,
    outcome: outcome?.scope === scope ? outcome : undefined,
    note,
    setNote: (text: string) => setDraft({ scope, text }),
    consult,
  };
}

export type BraveAdviceSession = ReturnType<typeof useBraveAdvice>;

export function BraveAdvice({ session, onConsult }: { session: BraveAdviceSession; onConsult?: () => void }) {
  const { pending, outcome, note, setNote } = session;
  const result = outcome?.result;
  return <div className="brave-advice">
    <h4>Sugerencias de Gemini</h4>
    <p>Gemini usa el análisis de Brave, los títulos y direcciones de hasta ocho pestañas recientes y el resumen escrito del informe disponible.</p>
    {onConsult && <>
      <details>
        <summary>Añadir texto privado</summary>
        <label className="brave-advice-note">Contexto para Gemini
          <textarea rows={3} maxLength={BRAVE_ADVICE_NOTE_LIMIT} value={note} disabled={pending}
            onChange={event => setNote(event.target.value)} />
        </label>
      </details>
      <button type="button" className="secondary" disabled={pending} onClick={onConsult}>Consultar a Gemini</button>
    </>}
    <div aria-live="polite">
      {pending ? <p>Preparando sugerencias de Gemini…</p> : result?.status === 'ok' && <>
        <p>{result.summary}</p>
        <ol>{result.actions.map(action => <li key={action}>{action}</li>)}</ol>
        <small>{result.model}{outcome?.organized ? ' · Después de organizar Brave' : ''}
          {outcome?.tabCount ? ` · ${outcome.tabCount} pestañas` : ''}{outcome?.reportIncluded ? ' · Informe de TrackMaster' : ''}</small>
      </>}
      {!pending && outcome && result?.status === 'ok' && outcome.tabCount === undefined &&
        <p>Recarga la extensión TrackMaster · Contexto Digital en Brave para incluir los títulos y las direcciones de las pestañas.</p>}
      {!pending && result && result.status !== 'ok' && <p>{messages[result.status]}</p>}
    </div>
  </div>;
}
