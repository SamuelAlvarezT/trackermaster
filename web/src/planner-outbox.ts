export type ChoiceDraft = {
  id: string;
  day: string;
  activity: string;
  minutes: number;
  stepId?: string;
  baseRevision?: number;
};

export type PendingChoice = ChoiceDraft & {
  operation: string;
  state: 'pending' | 'conflict';
};

export function choiceOutbox(storage: Storage, uid: string, dataset: string) {
  const prefix = 'trackmaster:choices:' + uid + ':' + dataset + ':';
  const read = (id: string): PendingChoice | undefined => {
    const raw = storage.getItem(prefix + id);
    return raw ? JSON.parse(raw) as PendingChoice : undefined;
  };
  return {
    prefix,
    pending() {
      const items: PendingChoice[] = [];
      for (let index = 0; index < storage.length; index++) {
        const key = storage.key(index);
        if (!key?.startsWith(prefix)) continue;
        const value = read(key.slice(prefix.length));
        if (value) items.push(value);
      }
      return items;
    },
    add(choice: ChoiceDraft) {
      if (read(choice.id)) throw Error('choice already queued');
      storage.setItem(prefix + choice.id, JSON.stringify({...choice, operation:crypto.randomUUID(), state:'pending'}));
    },
    finish(choice: PendingChoice, conflict: boolean) {
      if (read(choice.id)?.operation !== choice.operation) return;
      if (conflict) storage.setItem(prefix + choice.id, JSON.stringify({...choice, state:'conflict'}));
      else storage.removeItem(prefix + choice.id);
    },
    discard(id: string) {
      storage.removeItem(prefix + id);
    },
  };
}
