import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { afterAll, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { assertFails, assertSucceeds, initializeTestEnvironment, type RulesTestEnvironment } from '@firebase/rules-unit-testing';
import { collection, deleteDoc, doc, getDoc, getDocs, query, runTransaction, serverTimestamp, setDoc, updateDoc, where, writeBatch } from 'firebase/firestore';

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
  it('keeps synced sleep private and requires an Android write proof for the active dataset', async () => {
    await env.withSecurityRulesDisabled(async context => {
      const db = context.firestore();
      await setDoc(doc(db, `users/${owner}/meta/sync`), { datasetId: 'current' });
      await setDoc(doc(db, 'privateCloud/agent'), { ownerUid: owner, uid: 'assistant-agent' });
    });
    const database = env.authenticatedContext(owner).firestore();
    const path = `users/${owner}/datasets/current/sleep_days/2026-12-28`;
    const reference = doc(database, path);
    const token = randomUUID();
    const record = {
      day: '2026-12-28', zoneId: 'America/Bogota', durationMs: 7_200_000,
      sessions: [{ source: 'HEALTH_CONNECT', durationMs: 7_200_000, startMs: 1, endMs: 7_200_001 }],
      writeToken: token, updatedAt: serverTimestamp(),
    };
    await assertFails(setDoc(reference, record));
    const batch = writeBatch(database);
    batch.set(doc(database, `users/${owner}/writerProof/${token}`), { key, at: serverTimestamp() });
    batch.set(reference, record);
    await assertSucceeds(batch.commit());
    await assertSucceeds(getDoc(reference));
    await assertSucceeds(getDocs(collection(database, `users/${owner}/datasets/current/sleep_days`)));
    for (const uid of ['assistant-agent', 'outsider']) {
      await assertFails(getDoc(doc(env.authenticatedContext(uid).firestore(), path)));
    }
    await assertFails(getDocs(collection(database, `users/${owner}/datasets/old/sleep_days`)));
  });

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
    await assertSucceeds(updateDoc(selected, { stepId: 'legacy-1', revision: 2 }));
    await assertFails(updateDoc(selected, { stepId: 'different-step', revision: 3 }));
    await assertFails(setDoc(selected, { ...choice, revision: 3 }));
    await assertSucceeds(updateDoc(selected, { minutes: 40, revision: 3 }));
    await assertFails(setDoc(doc(db, base + 'not-a-step'), { ...choice, activity: '7', start: 10,
      kind: 'block', stepId: 'legacy-1' }));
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
  it('keeps a removed choice revision across recreation and rejects stale edits and deletes', async () => {
    await env.withSecurityRulesDisabled(async context => {
      await setDoc(doc(context.firestore(), `users/${owner}/meta/sync`), { datasetId: 'current' });
    });
    const pc = env.authenticatedContext(owner).firestore();
    const android = env.authenticatedContext(owner).firestore();
    const day = '2026-12-29';
    const path = `users/${owner}/plans/current/entries/${day}_7_0`;
    const pcEntry = doc(pc, path);
    const androidEntry = doc(android, path);
    const choice = {day,kind:'choice',activity:'7_0',title:'',start:-1,minutes:30,revision:1,stepId:'old-step'};
    await assertSucceeds(setDoc(pcEntry, choice));
    const draftRevision = (await getDoc(pcEntry)).data()?.revision;
    const removed = { kind:'removed_choice', day, revision:2 };
    await assertFails(deleteDoc(androidEntry));
    await assertFails(setDoc(androidEntry, {...removed, minutes:30}));
    await assertSucceeds(setDoc(androidEntry, removed));
    await assertFails(setDoc(pcEntry, {...choice, revision:2, minutes:20}));
    await assertFails(setDoc(pcEntry, choice));
    await assertSucceeds(setDoc(androidEntry, {...choice, stepId:'new-step', revision:3, minutes:50}));

    const staleSave = (remove: boolean) => runTransaction(pc, async tx => {
      const current = (await tx.get(pcEntry)).data();
      if (current?.kind !== 'choice' || current.revision !== draftRevision) throw Error('conflict');
      if (remove) tx.set(pcEntry, removed);
      else tx.set(pcEntry, {...choice, revision:2, minutes:15});
    });
    await expect(staleSave(false)).rejects.toThrow('conflict');
    await expect(staleSave(true)).rejects.toThrow('conflict');
    expect((await getDoc(pcEntry)).data()).toMatchObject({kind:'choice', revision:3, minutes:50, stepId:'new-step'});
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
  it('shares daily order only with the active owner and requires the next revision', async () => {
    await env.withSecurityRulesDisabled(async context => {
      await setDoc(doc(context.firestore(), `users/${owner}/meta/sync`), { datasetId: 'current' });
    });
    const db = env.authenticatedContext(owner).firestore();
    const path = `users/${owner}/plans/current/days/2026-12-29`;
    const value = {day:'2026-12-29', order:['2026-12-29_7','2026-12-29_8_0'], important:['2026-12-29_8_0'], revision:1};
    await assertSucceeds(setDoc(doc(db,path), value));
    await assertSucceeds(getDoc(doc(db,path)));
    await assertFails(getDoc(doc(env.authenticatedContext('other').firestore(),path)));
    await assertFails(setDoc(doc(db,path.replace('/current/','/old/')),value));
    await assertFails(updateDoc(doc(db,path),{order:[...value.order].reverse(),revision:1}));
    await assertFails(updateDoc(doc(db,path),{important:'2026-12-29_7',revision:2}));
    await assertSucceeds(updateDoc(doc(db,path),{order:[...value.order].reverse(),revision:2}));
  });
  it('seals choices on a closed day while permitting calendar changes and explicit reopening', async () => {
    await env.withSecurityRulesDisabled(async context => {
      await setDoc(doc(context.firestore(), `users/${owner}/meta/sync`), { datasetId: 'current' });
    });
    const db = env.authenticatedContext(owner).firestore();
    const day = '2026-12-29';
    const path = `users/${owner}/plans/current`;
    const review = doc(db,path,'days',day);
    const old = doc(db,path,'entries',day+'_7_0');
    const choice = {day,kind:'choice',activity:'7_0',title:'',start:-1,minutes:30,revision:1};
    await assertSucceeds(setDoc(old,choice));
    await assertSucceeds(setDoc(review,{day,order:[],important:[],revision:1,review:{
      closedAt:serverTimestamp(),completed:0,pending:1,unavailable:0,plannedMinutes:30,pendingMinutes:30,
    }}));
    await assertFails(updateDoc(old,{minutes:40,revision:2}));
    await assertFails(setDoc(old,{kind:'removed_choice',day,revision:2}));
    await assertFails(setDoc(doc(db,path,'entries',day+'_8'),{...choice,activity:'8'}));
    await assertFails(setDoc(review,{day,order:[],important:[],revision:2}));
    await assertSucceeds(updateDoc(old,{stepId:'legacy-0',revision:2}));
    await assertSucceeds(setDoc(doc(db,path,'entries','calendar-block'),{...choice,kind:'block',start:550}));
    await assertSucceeds(updateDoc(review,{review:null,revision:2}));
    await assertSucceeds(updateDoc(old,{minutes:45,revision:3}));
    const move = writeBatch(db);
    const nextDay = '2026-12-30';
    const next = doc(db,path,'entries',nextDay+'_7_0');
    const audit = doc(db,path,'reschedules','move-7');
    const event = {day,destination:nextDay,activity:'7_0',createdAt:serverTimestamp()};
    await assertSucceeds(setDoc(next,{...choice,day:nextDay}));
    await assertSucceeds(setDoc(next,{kind:'removed_choice',day:nextDay,revision:2}));
    await assertFails(setDoc(audit,event));
    move.set(next,{...choice,day:nextDay,minutes:45,stepId:'legacy-0',revision:3});
    move.set(old,{kind:'removed_choice',day,revision:4});
    move.set(audit,event);
    await assertSucceeds(move.commit());
    await assertSucceeds(getDoc(audit));
    await assertFails(getDoc(doc(env.authenticatedContext('other').firestore(),path,'reschedules','move-7')));
    await assertFails(updateDoc(audit,{createdAt:serverTimestamp()}));
    const originalBlock = (await getDoc(doc(db,path,'entries','calendar-block'))).data();
    if ((await getDoc(old)).data()?.kind !== 'removed_choice' || (await getDoc(old)).data()?.revision !== 4 ||
        (await getDoc(next)).data()?.stepId !== 'legacy-0' || (await getDoc(next)).data()?.revision !== 3 ||
        originalBlock?.day !== day || originalBlock.start !== 550) throw Error('Rescheduling changed the calendar reference');
  });
  it('preserves legacy closures and validates the measured overload of new closures', async () => {
    const db = env.authenticatedContext(owner).firestore();
    const day = '2026-12-30';
    await env.withSecurityRulesDisabled(async context => {
      await setDoc(doc(context.firestore(), `users/${owner}/meta/sync`), {datasetId:'current'});
    });
    const ref = doc(db,`users/${owner}/plans/current/days/${day}`);
    const review = {closedAt:serverTimestamp(),completed:1,pending:2,unavailable:0,plannedMinutes:90,pendingMinutes:70};
    const plan = {day,order:[],important:[],revision:1};
    await assertFails(setDoc(ref,{...plan,review:{...review,overloadMinutes:-1}}));
    await assertSucceeds(setDoc(ref,{...plan,review:{...review,overloadMinutes:35}}));
    await assertSucceeds(updateDoc(ref,{review:null,revision:2}));
  });
  it('shares the pending habit summary only with the owner and accepts only Android proof', async () => {
    await env.withSecurityRulesDisabled(async context => {
      await setDoc(doc(context.firestore(), `users/${owner}/meta/sync`), {datasetId:'current'});
    });
    const db = env.authenticatedContext(owner).firestore();
    const path = `users/${owner}/datasets/current/agenda_habits/2026-12-29`;
    const token = randomUUID();
    const summary = {day:'2026-12-29',items:[{id:'2',minutes:12}],writeToken:token,updatedAt:serverTimestamp()};
    await assertFails(setDoc(doc(db,path),summary));
    const batch = writeBatch(db);
    batch.set(doc(db,`users/${owner}/writerProof/${token}`),{key,at:serverTimestamp()});
    batch.set(doc(db,path),summary);
    await assertSucceeds(batch.commit());
    await assertSucceeds(getDoc(doc(db,path)));
    await assertFails(getDoc(doc(env.authenticatedContext('other').firestore(),path)));
  });
  it('validates recurring blocks and moves an occurrence without changing the linked step or the series template', async () => {
    await env.withSecurityRulesDisabled(async context => {
      await setDoc(doc(context.firestore(), `users/${owner}/meta/sync`), {datasetId:'current'});
    });
    const db = env.authenticatedContext(owner).firestore();
    const path = `users/${owner}/plans/current`;
    const recurring = doc(db,path,'calendar_series','study');
    const day = '2026-12-29';
    const template = {kind:'block',day,activity:'2_0',stepId:'legacy-0',title:'',start:600,minutes:45,
      repeat:'weekly',until:null,skipped:[],category:'study',flexible:true,revision:1};
    await assertSucceeds(setDoc(recurring,template));
    await assertFails(setDoc(doc(db,path,'calendar_series','invalid'),{...template,start:1430}));
    await assertFails(setDoc(doc(db,path,'calendar_series','invalid'),{...template,until:'2026-12-28'}));
    await assertFails(setDoc(doc(db,path.replace('/current','/retired'),'calendar_series','wrong-dataset'),template));
    await assertFails(getDoc(doc(env.authenticatedContext('other').firestore(),path,'calendar_series','study')));
    await assertFails(updateDoc(recurring,{stepId:'legacy-1',revision:2}));
    await assertFails(updateDoc(recurring,{skipped:[day],revision:1}));
    const override = doc(db,path,'entries','occ-study-'+day);
    const batch = writeBatch(db);
    batch.update(recurring,{skipped:[day],revision:2});
    batch.set(override,{kind:'block',day:'2026-12-30',activity:'2_0',stepId:'legacy-0',title:'',
      start:720,minutes:45,revision:1,category:'study',flexible:true});
    await assertSucceeds(batch.commit());
    const series = (await getDoc(recurring)).data();
    const moved = (await getDoc(override)).data();
    if (series?.start !== 600 || moved?.start !== 720 || moved.stepId !== 'legacy-0') {
      throw Error('Unexpected series or occurrence data');
    }
    await assertFails(setDoc(override,{kind:'block',day:'2026-12-30',activity:'2_0',stepId:'legacy-0',
      title:'',start:750,minutes:45,revision:2}));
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
