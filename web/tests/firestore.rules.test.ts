import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { afterAll, beforeAll, beforeEach, describe, it } from 'vitest';
import { assertFails, assertSucceeds, initializeTestEnvironment, type RulesTestEnvironment } from '@firebase/rules-unit-testing';
import { collection, doc, getDoc, getDocs, query, serverTimestamp, setDoc, updateDoc, where, writeBatch } from 'firebase/firestore';

let env: RulesTestEnvironment;
const key = 'a'.repeat(64); // Emulator fixture only, never a production credential.
const owner = 'personal-owner';
const path = `users/${owner}/datasets/dataset/tasks/task-one`;
const record = (revision = 1, deleted = false) => ({ schemaVersion: 1, kind: 'tasks',
  recordKey: '31', revision, deleted, eventDay: 20732, data: deleted ? {} : { id: '1', title: 'Personal', completed: '0' },
  updatedAt: serverTimestamp() });
async function mobileWrite(revision = 1, deleted = false, writer = owner, secret = key) {
  const db = env.authenticatedContext(writer).firestore();
  const token = randomUUID();
  const batch = writeBatch(db);
  batch.set(doc(db, `users/${owner}/writerProof/${token}`), { key: secret, at: serverTimestamp() });
  batch.set(doc(db, path), { ...record(revision, deleted), writeToken: token });
  return batch.commit();
}
beforeAll(async () => {
  env = await initializeTestEnvironment({ projectId: 'demo-trackmaster', firestore: {
    host: '127.0.0.1', port: Number(process.env.TRACKMASTER_TEST_PORT ?? 8085), rules: readFileSync('../firestore.rules', 'utf8'),
  }});
});
beforeEach(async () => {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async context => {
    await setDoc(doc(context.firestore(), 'privateCloud/owner'), { uid: owner, writerKey: key });
  });
});
afterAll(async () => { await env?.cleanup(); });

describe('owner read access and Android-only writer capability', () => {
  it('shares the active planner, isolates owners and rejects stale changes and invalid times', async () => {
    await env.withSecurityRulesDisabled(async ctx => {
      await setDoc(doc(ctx.firestore(), `users/${owner}/meta/sync`), { datasetId: 'current' });
    });
    const db = env.authenticatedContext(owner).firestore();
    const base = `users/${owner}/plans/current/entries/`;
    const choice = { day: '2026-12-15', kind: 'choice', activity: '7_1', title: '', minutes: 30, start: -1, revision: 1 };
    const selected = doc(db, base + '2026-12-15_7_1');
    await assertSucceeds(setDoc(selected, choice));
    await assertFails(setDoc(doc(db, base + 'duplicate'), choice));
    const block = doc(db, base + 'slot');
    await assertSucceeds(setDoc(block, { ...choice, start: 540, kind: 'block' }));
    await assertFails(updateDoc(block, { start: 1430, revision: 2 }));
    await assertSucceeds(updateDoc(block, { start: 600, revision: 2 }));
    await assertFails(updateDoc(block, { start: 500, revision: 2 }));
    await assertFails(getDoc(doc(env.authenticatedContext('other').firestore(), base + 'slot')));
    await assertFails(getDoc(doc(db, base.replace('current', 'old') + 'slot')));
    await assertSucceeds(setDoc(doc(db, base + 'appointment'), { ...choice, kind: 'block', activity: '', title: 'Cita', start: 700 }));
    const result = await getDoc(selected);
    if (result.data()?.start !== -1) throw Error('Moving a block changed the choice');
    const request = doc(db, base.replace('/entries/', '/requests/') + 'capture');
    await assertSucceeds(setDoc(request, {
      action: 'create', title: 'Presentación', activity: '', revision: 0, status: 'queued', created: serverTimestamp(),
    }));
    const edit = {action:'edit', title:'{"title":"Presentación","priority":"Alta","estimate":30}', activity:'42',
      revision:1, status:'queued', created: serverTimestamp()};
    const editPath = base.replace('/entries/', '/requests/');
    await assertSucceeds(setDoc(doc(db,editPath+'edit'),edit));
    await assertFails(setDoc(doc(db,editPath+'no-revision'),{...edit,revision:0}));
    await assertFails(setDoc(doc(db,editPath+'subtask-edit'),{...edit,activity:'42_0'}));
    await assertFails(updateDoc(request, { status: 'applied', writeToken: 'missing' }));
    const token = randomUUID();
    const acknowledgement = writeBatch(db);
    acknowledgement.set(doc(db, `users/${owner}/writerProof/${token}`), { key, at: serverTimestamp() });
    acknowledgement.update(request, { status: 'applied', writeToken: token });
    await assertSucceeds(acknowledgement.commit());
  });
  it('lets Android report its queue and only the owner read it', async () => {
    const db = env.authenticatedContext(owner).firestore();
    const progressPath = `users/${owner}/meta/progress`;
    const progress = doc(db, progressPath);
    const data = { pending: 21932, phase: 'uploading', updatedAt: serverTimestamp() };
    await assertFails(setDoc(progress, { ...data, writeToken: 'missing' }));

    const token = randomUUID();
    const batch = writeBatch(db);
    batch.set(doc(db, `users/${owner}/writerProof/${token}`), { key, at: serverTimestamp() });
    batch.set(progress, { ...data, writeToken: token });
    await assertSucceeds(batch.commit());
    await assertSucceeds(getDoc(progress));
    await assertFails(getDoc(doc(env.authenticatedContext('someone-else').firestore(), progressPath)));
  });
  it('accepts a full Android page within the batched rule access limits', async () => {
    const db = env.authenticatedContext(owner).firestore();
    const token = randomUUID();
    const batch = writeBatch(db);
    batch.set(doc(db, `users/${owner}/writerProof/${token}`), { key, at: serverTimestamp() });
    for (let i = 0; i < 50; i++) {
      batch.set(doc(db, `users/${owner}/datasets/dataset/tasks/task-${i}`), { ...record(i + 1), writeToken: token });
    }
    await assertSucceeds(batch.commit());
  });
  it('accepts a page of 50 habit logs with one writer proof', async () => {
    const db = env.authenticatedContext(owner).firestore();
    const token = randomUUID();
    const batch = writeBatch(db);
    batch.set(doc(db, `users/${owner}/writerProof/${token}`), { key, at: serverTimestamp() });
    for (let i = 0; i < 50; i++) {
      batch.set(doc(db, `users/${owner}/datasets/dataset/habit_logs/log-${i}`), {
        ...record(i + 1), kind: 'habit_logs', recordKey: String(i),
        data: { habitId: '1', durationMs: '900000' }, writeToken: token,
      });
    }
    await assertSucceeds(batch.commit());
  });
  it('accepts a mobile batch, then allows reading without a connected phone', async () => {
    await assertSucceeds(mobileWrite());
    await assertSucceeds(getDoc(doc(env.authenticatedContext(owner).firestore(), path)));
    await assertFails(getDoc(doc(env.authenticatedContext('someone-else').firestore(), path)));
    await assertFails(getDoc(doc(env.unauthenticatedContext().firestore(), path)));
  });
  it('denies writes from the web even when signed into the owner Google account', async () => {
    const db = env.authenticatedContext(owner).firestore();
    await assertFails(setDoc(doc(db, path), { ...record(), writeToken: 'missing' }));
    await assertFails(mobileWrite(1, false, owner, 'b'.repeat(64)));
    await assertFails(mobileWrite(1, false, 'someone-else'));
  });
  it('keeps the writer key and proofs unreadable, and prevents refreshing old proofs', async () => {
    await mobileWrite();
    const db = env.authenticatedContext(owner).firestore();
    await assertFails(getDoc(doc(db, 'privateCloud/owner')));
    await assertFails(getDocs(collection(db, `users/${owner}/writerProof`)));
    const snapshot = await getDoc(doc(db, path));
    const token = snapshot.data()!.writeToken;
    await assertFails(updateDoc(doc(db, `users/${owner}/writerProof/${token}`), { at: serverTimestamp() }));
    await assertFails(setDoc(doc(db, path), { ...record(2), writeToken: token }));
  });
  it('preserves deletion and rejects delayed updates with lower revisions', async () => {
    await assertSucceeds(mobileWrite(1));
    await assertSucceeds(mobileWrite(3, true));
    await assertFails(mobileWrite(2));
    const db = env.authenticatedContext(owner).firestore();
    const q = query(collection(db, `users/${owner}/datasets/dataset/tasks`), where('deleted', '==', false));
    const snapshot = await assertSucceeds(getDocs(q));
    if (snapshot.size !== 0) throw new Error('Deleted task appeared in the dashboard');
    await assertSucceeds(mobileWrite(4));
  });
  it('publishes sync metadata only with a fresh proof and fails closed without owner configuration', async () => {
    const db = env.authenticatedContext(owner).firestore();
    const token = randomUUID();
    const batch = writeBatch(db);
    batch.set(doc(db, `users/${owner}/writerProof/${token}`), { key, at: serverTimestamp() });
    batch.set(doc(db, `users/${owner}/meta/sync`), { schemaVersion: 1, datasetId: 'dataset', writeToken: token, lastCompletedAt: serverTimestamp() });
    await assertSucceeds(batch.commit());
    await assertFails(setDoc(doc(db, `users/${owner}/meta/sync`), { datasetId: 'tampered' }));
    await env.clearFirestore();
    await assertFails(mobileWrite());
  });
});
