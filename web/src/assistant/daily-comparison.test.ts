import { afterEach, describe, expect, it, vi } from 'vitest';
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { comparisonBudget, compareDailySynthetic, dailyRetryBudget, retryDailyFallback, DAILY_MODELS } from '../../agent/daily-comparison';
import { quotaDay } from '../../agent/intelligence';

const paths: string[] = [];
const key = 'fictional-test-key-0000000000';
function meter(dir: string, calls: number, day = quotaDay()) {
  const model = { calls, valid: calls, input: 10 * calls, output: 5 * calls, ms: calls, limited: 0, last: 'ok' };
  writeFileSync(join(dir, 'meter.json'), JSON.stringify({ day, calls, models: { [DAILY_MODELS[0]]: model }, history: [] }));
}
function temp() { const path = mkdtempSync(join(tmpdir(), 'trackmaster-comparison-')); paths.push(path); return path; }
function eligibleReceipt(dir: string, date = new Date().toISOString()) {
  const receipt = { date, status: 'incomplete', syntheticOnly: true, modelCalls: 2, preflight: { status: 'ok' }, models: [
    { model: DAILY_MODELS[0], attempted: true, valid: true, status: 'ok' },
    { model: DAILY_MODELS[1], attempted: true, valid: false, status: 'network:timeout' },
  ] };
  writeFileSync(join(dir, 'daily-comparison.json'), JSON.stringify(receipt));
}
afterEach(() => { vi.unstubAllGlobals(); for (const path of paths.splice(0)) rmSync(path, { recursive: true, force: true }); });

describe('bounded daily synthetic comparison', () => {
  it('blocks an exhausted or incomplete budget without authentication, network, receipt, or meter mutation', async () => {
    const dir = temp(); meter(dir, 10);
    const before = readFileSync(join(dir, 'meter.json'), 'utf8');
    const fetch = vi.fn(); vi.stubGlobal('fetch', fetch);
    expect(comparisonBudget(dir, { dailyLimit: 6 })).toMatchObject({ used: 10, remaining: 0, ready: false });
    expect(await compareDailySynthetic(dir, { dailyLimit: 6 }, key)).toMatchObject({ status: 'blocked', modelCalls: 0 });
    expect(fetch).not.toHaveBeenCalled(); expect(existsSync(join(dir, 'daily-comparison.json'))).toBe(false);
    expect(readFileSync(join(dir, 'meter.json'), 'utf8')).toBe(before);
    meter(dir, 5);
    expect(comparisonBudget(dir, { dailyLimit: 6 })).toMatchObject({ remaining: 1, ready: false });
  });
  it('refuses missing or malformed state and reads a closed prior day without resetting it', () => {
    const dir = temp();
    expect(comparisonBudget(dir, { dailyLimit: 6 }).reason).toBe('missing-meter');
    writeFileSync(join(dir, 'meter.json'), '{');
    expect(comparisonBudget(dir, { dailyLimit: 6 }).reason).toBe('invalid-meter');
    meter(dir, 10, '2020-01-01');
    const before = readFileSync(join(dir, 'meter.json'), 'utf8');
    expect(comparisonBudget(dir, { dailyLimit: 6 })).toMatchObject({ ready: true, used: 0, remaining: 6 });
    expect(readFileSync(join(dir, 'meter.json'), 'utf8')).toBe(before);
  });
  it('uses the same fictional complete case exactly twice, counts token deltas, and never contacts Firebase', async () => {
    const dir = temp(); meter(dir, 4);
    const fetch = vi.fn(async (_url: string, init?: RequestInit) => init?.method === 'GET'
      ? { ok: true, json: async () => ({ models: [] }) }
      : { ok: true, json: async () => ({ output_text: '{"summary":"Buen avance","actions":["Revisa prioridades"]}', usageMetadata: { promptTokenCount: 123, candidatesTokenCount: 45 } }) });
    vi.stubGlobal('fetch', fetch);
    const result = await compareDailySynthetic(dir, { dailyLimit: 6 }, key);
    expect(result).toMatchObject({ status: 'both-valid', modelCalls: 2, syntheticOnly: true });
    expect(fetch).toHaveBeenCalledTimes(3);
    const posts = fetch.mock.calls.filter(([, init]) => init?.method === 'POST');
    expect(posts.map(([url]) => url)).toEqual(DAILY_MODELS.map(m => `https://generativelanguage.googleapis.com/v1beta/models/${m}:generateContent`));
    expect(posts[0][1]?.body).toBe(posts[1][1]?.body);
    expect(String(posts[0][1]?.body)).toContain('complete');
    expect(String(posts[0][1]?.body)).not.toMatch(/fake-a|Ficha ficticia|money|journal|ownerUid/);
    expect(result.models.map(m => [m.inputTokens,m.outputTokens])).toEqual([[123,45],[123,45]]);
    expect(comparisonBudget(dir, { dailyLimit: 6 })).toMatchObject({ used: 6, ready: false });
    const receipt = readFileSync(join(dir, 'daily-comparison.json'), 'utf8');
    expect(receipt).not.toContain(key); expect(receipt).toContain('both-valid');
  });
  it('counts rate-limit failures and stops rather than retrying or requesting a second model', async () => {
    const dir = temp(); meter(dir, 0);
    const fetch = vi.fn(async (_url: string, init?: RequestInit) => init?.method === 'GET'
      ? { ok: true, json: async () => ({ models: [] }) }
      : { ok: false, status: 429, json: async () => ({ error: { status: 'RESOURCE_EXHAUSTED' } }) });
    vi.stubGlobal('fetch', fetch);
    expect(await compareDailySynthetic(dir, { dailyLimit: 6 }, key)).toMatchObject({ status: 'incomplete', modelCalls: 1 });
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(comparisonBudget(dir, { dailyLimit: 6 }).reason).toBe('model-limited');
  });
  it('omits generations on failed authentication', async () => {
    const dir = temp(); meter(dir, 0);
    const fetch = vi.fn(async () => ({ ok: false, status: 403, json: async () => ({ error: { status: 'PERMISSION_DENIED' } }) }));
    vi.stubGlobal('fetch', fetch);
    expect(await compareDailySynthetic(dir, { dailyLimit: 6 }, key)).toMatchObject({ status: 'preflight-failed', modelCalls: 0 });
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(comparisonBudget(dir, { dailyLimit: 6 }).used).toBe(0);
  });
  it('retries only the timed-out fallback once, preserves the original, and consumes one remaining call', async () => {
    const dir = temp(); meter(dir, 5); eligibleReceipt(dir);
    const before = readFileSync(join(dir, 'daily-comparison.json'), 'utf8');
    expect(dailyRetryBudget(dir, { dailyLimit: 6 })).toMatchObject({ ready: true, remaining: 1, maxGenerations: 1, model: DAILY_MODELS[1] });
    const fetch = vi.fn(async (_url: string, init?: RequestInit) => init?.method === 'GET'
      ? { ok: true, json: async () => ({ models: [] }) }
      : { ok: true, json: async () => ({ output_text: '{"summary":"Buen avance","actions":["Revisa prioridades"]}', usageMetadata: { promptTokenCount: 127, candidatesTokenCount: 76 } }) });
    vi.stubGlobal('fetch', fetch);
    const result = await retryDailyFallback(dir, { dailyLimit: 6 }, key);
    expect(result).toMatchObject({ status: 'both-valid-after-retry', modelCalls: 1, syntheticOnly: true, timeoutMs: 35000 });
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(fetch.mock.calls.filter(([, init]) => init?.method === 'POST').map(([url]) => url)).toEqual([`https://generativelanguage.googleapis.com/v1beta/models/${DAILY_MODELS[1]}:generateContent`]);
    expect(readFileSync(join(dir, 'daily-comparison.json'), 'utf8')).toBe(before);
    expect(comparisonBudget(dir, { dailyLimit: 6 }).used).toBe(6);
    expect(await retryDailyFallback(dir, { dailyLimit: 6 }, key)).toMatchObject({ status: 'blocked', modelCalls: 0 });
    expect(fetch).toHaveBeenCalledTimes(2);
  });
  it('blocks repeated retry even when budget remains and preflight failed', async () => {
    const dir = temp(); meter(dir, 2); eligibleReceipt(dir);
    const fetch = vi.fn(async () => ({ ok: false, status: 403, json: async () => ({}) }));
    vi.stubGlobal('fetch', fetch);
    expect(await retryDailyFallback(dir, { dailyLimit: 6 }, key)).toMatchObject({ status: 'preflight-failed', modelCalls: 0 });
    expect(dailyRetryBudget(dir, { dailyLimit: 6 })).toMatchObject({ ready: false, reason: 'retry-already-reserved' });
    expect(await retryDailyFallback(dir, { dailyLimit: 6 }, key)).toMatchObject({ status: 'blocked', modelCalls: 0 });
    expect(fetch).toHaveBeenCalledTimes(1);
  });
  it('does not retry an old or missing comparison, or a different error', async () => {
    const dir = temp(); meter(dir, 2);
    const fetch = vi.fn(); vi.stubGlobal('fetch', fetch);
    expect(dailyRetryBudget(dir, { dailyLimit: 6 }).reason).toBe('missing-or-invalid-comparison');
    eligibleReceipt(dir, '2020-01-01T00:00:00Z');
    expect(dailyRetryBudget(dir, { dailyLimit: 6 }).reason).toBe('no-eligible-same-day-timeout');
    eligibleReceipt(dir);
    const p = join(dir, 'daily-comparison.json');
    writeFileSync(p, readFileSync(p, 'utf8').replace('network:timeout','HTTP 429'));
    expect(await retryDailyFallback(dir, { dailyLimit: 6 }, key)).toMatchObject({ status: 'blocked', modelCalls: 0 });
    expect(fetch).not.toHaveBeenCalled();
  });
});
