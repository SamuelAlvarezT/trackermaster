export type DailyPlan = {
  day: string;
  order: string[];
  important: string[];
  revision: number;
  review?: DailyReview | null;
};

export type DailyReview = {
  completed: number;
  pending: number;
  unavailable: number;
  plannedMinutes: number;
  pendingMinutes: number;
  overloadMinutes?: number;
};

export function reviewChoices(choices: readonly { minutes: number; done?: boolean }[]): DailyReview {
  return {
    completed: choices.filter(choice => choice.done === true).length,
    pending: choices.filter(choice => choice.done === false).length,
    unavailable: choices.filter(choice => choice.done === undefined).length,
    plannedMinutes: choices.reduce((sum, choice) => sum + choice.minutes, 0),
    pendingMinutes: choices.reduce((sum, choice) => sum + (choice.done === false ? choice.minutes : 0), 0),
  };
}

type ChoiceTime = { activity: string; minutes: number };
type BlockTime = ChoiceTime & { start: number };

export function orderedChoices<T extends { id: string }>(choices: T[], order: readonly string[]) {
  const positions = new Map(order.map((id, index) => [id, index]));
  return [...choices].sort((a, b) =>
    (positions.get(a.id) ?? Number.MAX_SAFE_INTEGER) - (positions.get(b.id) ?? Number.MAX_SAFE_INTEGER)
    || a.id.localeCompare(b.id));
}

export function agendaCapacity(choices: readonly ChoiceTime[], blocks: readonly BlockTime[], [from, until]: readonly [number, number]) {
  if (!Number.isInteger(from) || !Number.isInteger(until) || from < 0 || until > 1440 || from >= until) return null;
  const occupied = new Array<boolean>(until - from).fill(false);
  const reservedFor = new Array<string | null>(until - from).fill(null);
  for (const block of blocks) {
    if (!Number.isInteger(block.start) || block.start < 0 || block.start >= 1440 ||
        !Number.isInteger(block.minutes) || block.minutes < 1 || block.minutes > 1440) continue;
    for (let minute = Math.max(from, block.start); minute < Math.min(until, block.start + block.minutes); minute++) {
      const index = minute - from;
      if (!occupied[index]) reservedFor[index] = block.activity || null;
      else if (reservedFor[index] !== block.activity) reservedFor[index] = null;
      occupied[index] = true;
    }
  }
  const coverage = new Map<string, number>();
  for (const activity of reservedFor) {
    if (activity) coverage.set(activity, (coverage.get(activity) ?? 0) + 1);
  }
  const demand = new Map<string, number>();
  for (const choice of choices) {
    if (!Number.isInteger(choice.minutes) || choice.minutes < 1 || choice.minutes > 1440) continue;
    demand.set(choice.activity, (demand.get(choice.activity) ?? 0) + choice.minutes);
  }
  const unreserved = [...demand].reduce((sum, [activity, minutes]) => sum + Math.max(0, minutes - (coverage.get(activity) ?? 0)), 0);
  const booked = occupied.filter(Boolean).length;
  const balance = until - from - booked - unreserved;
  return { occupied: booked, unreserved, free: Math.max(0, balance), excess: Math.max(0, -balance) };
}
