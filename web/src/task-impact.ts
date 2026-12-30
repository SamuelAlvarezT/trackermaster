export const quadrants = ['HIGH_LOW','HIGH_HIGH','LOW_LOW','LOW_HIGH','UNRATED'] as const;
export type ImpactQuadrant = typeof quadrants[number];
export const quadrantLabels: Record<ImpactQuadrant,string> = {
  HIGH_LOW:'Alto impacto · Bajo esfuerzo', HIGH_HIGH:'Alto impacto · Alto esfuerzo',
  LOW_LOW:'Bajo impacto · Bajo esfuerzo', LOW_HIGH:'Bajo impacto · Alto esfuerzo',
  UNRATED:'Sin datos suficientes'
};
export function readScore(value: unknown): number | null {
  if (typeof value === 'string' && /^[1-5]$/.test(value)) return Number(value);
  return typeof value === 'number' && Number.isInteger(value) && value >= 1 && value <= 5 ? value : null;
}
export function impactQuadrant(impact: number|null, minutes: number|null, threshold=60): ImpactQuadrant {
  if (!Number.isInteger(threshold) || threshold < 1 || threshold > 1440) throw Error('invalid-threshold');
  if (readScore(impact) === null || minutes === null || !Number.isInteger(minutes) || minutes < 1 || minutes > 1440) return 'UNRATED';
  if (impact! >= 4) return minutes <= threshold ? 'HIGH_LOW' : 'HIGH_HIGH';
  return minutes <= threshold ? 'LOW_LOW' : 'LOW_HIGH';
}
