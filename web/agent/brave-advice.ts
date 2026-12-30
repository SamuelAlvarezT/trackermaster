import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { BRAVE_ADVICE_MAX_BYTES, readBraveAdviceContext, type BraveAdviceResult } from '../src/digital-context/brave-advice.ts';
import { plausibleGeminiKey } from './gemini-diagnostics.ts';
import { intelligence, productionGeminiOptions, quotaDay } from './intelligence.ts';
import { sanitizeMeter } from './meter-sync.ts';

export async function runBraveAdvice(
  directory: string,
  config: Parameters<typeof productionGeminiOptions>[0],
  body: string,
  geminiKey: () => unknown,
): Promise<BraveAdviceResult> {
  let context;
  try {
    if (Buffer.byteLength(body) > BRAVE_ADVICE_MAX_BYTES) return { status: 'invalid' };
    context = readBraveAdviceContext(JSON.parse(body));
  } catch { return { status: 'invalid' }; }

  const options = productionGeminiOptions(config);
  if (!options.networkEnabled) return { status: 'disabled' };
  const cap = options.dailyLimit ?? 0;
  if (!cap) return { status: 'quota' };
  const today = quotaDay();
  try {
    const meter = sanitizeMeter(JSON.parse(readFileSync(resolve(directory, 'meter.json'), 'utf8')), cap);
    if (meter.day > today) return { status: 'unavailable' };
    if (meter.day === today && meter.calls >= cap) return { status: 'quota' };
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code !== 'ENOENT') return { status: 'unavailable' };
  }

  let key: unknown;
  try { key = geminiKey(); } catch { return { status: 'credentials' }; }
  if (!plausibleGeminiKey(key)) return { status: 'credentials' };
  return intelligence(directory, 'brave-advice', { ...options, memory: false, quotaDayGuard: today }, key).adviseOnBrave(context);
}
