import { describe, expect, it, vi } from 'vitest';
import { checkPilot } from '../../agent/pilot';

const now = new Date('2026-12-24T23:00:00Z');
const syncedAt = new Date('2026-12-24T22:00:00Z').getTime();

describe('personal report pilot, read only', () => {
  it('selects a closed synchronized day without an existing report', async () => {
    const exists = vi.fn(async (day: string) => day === '2026-12-23');
    expect(await checkPilot('dataset', syncedAt, now, exists)).toEqual({ connected: true, fresh: true, completeThrough: '2026-12-23', candidate: '2026-12-22', modelCalls: 0, published: false });
    expect(exists.mock.calls).toEqual([['2026-12-23'], ['2026-12-22']]);
  });
  it('caps reads at seven days and does not choose an existing report', async () => {
    const exists = vi.fn(async () => true);
    expect((await checkPilot('dataset', syncedAt, now, exists)).candidate).toBeNull();
    expect(exists).toHaveBeenCalledTimes(7);
  });
  it('does not inspect reports on stale or invalid sync metadata', async () => {
    const exists = vi.fn(async () => false);
    for (const stamp of [0, null, NaN, now.getTime() + 360000]) {
      expect((await checkPilot('dataset', stamp, now, exists)).fresh).toBe(false);
    }
    expect(exists).not.toHaveBeenCalled();
  });
  it('does not select today, including at the local midnight boundary', async () => {
    const exists = vi.fn(async () => false);
    const midnight = new Date('2026-12-25T05:00:00Z');
    expect((await checkPilot('dataset', midnight.getTime() + 60000, midnight, exists)).candidate).toBe('2026-12-24');
    expect((await checkPilot('dataset', midnight.getTime(), new Date(midnight.getTime() - 60000), exists)).completeThrough).toBe('2026-12-23');
  });
  it('rejects invalid dataset paths and propagates failed server checks', async () => {
    const exists = vi.fn(async () => { throw Error('offline'); });
    await expect(checkPilot('a/b', syncedAt, now, exists)).rejects.toThrow('Invalid active dataset');
    expect(exists).not.toHaveBeenCalled();
    await expect(checkPilot('dataset', syncedAt, now, exists)).rejects.toThrow('offline');
  });
});
