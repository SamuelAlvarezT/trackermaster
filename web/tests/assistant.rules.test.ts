import { readFileSync } from 'node:fs';
import { randomUUID } from 'node:crypto';
import { beforeAll, beforeEach, afterAll, describe, it } from 'vitest';
import { assertFails, assertSucceeds, initializeTestEnvironment, type RulesTestEnvironment } from '@firebase/rules-unit-testing';
import { collection, deleteDoc, doc, getDoc, getDocs, serverTimestamp, setDoc, Timestamp, updateDoc, writeBatch } from 'firebase/firestore';
let env: RulesTestEnvironment;
const owner = 'owner', agent = 'agent', base = `users/${owner}/datasets/dataset`, key = 'a'.repeat(64);
const proposal = { id: 'proposal', reportId: 'weekly', habitId: 'habit', localHabitId: '1', recordKey: '31', status: 'pending', rulesVersion: 'fixed-step-v1', fromMinutes: 40, toMinutes: 35, baseRevision: 3, effectiveFrom: '2026-10-12', expiresAt: Timestamp.fromMillis(Date.now() + 86400000) };
const command = () => ({ proposalId: 'proposal', habitId: 'habit', localHabitId: '1', recordKey: '31', expectedRevision: 3, expectedTargetMs: 2400000, targetDurationMs: 2100000, effectiveFrom: '2026-10-12', status: 'queued', createdAt: serverTimestamp() });
beforeAll(async () => { env = await initializeTestEnvironment({ projectId: 'demo-trackmaster-assistant', firestore: { host: '127.0.0.1', port: Number(process.env.TRACKMASTER_TEST_PORT ?? 8085), rules: readFileSync('../firestore.rules', 'utf8') } }); });
beforeEach(async () => { await env.clearFirestore(); await env.withSecurityRulesDisabled(async c => {
  const db = c.firestore(); await setDoc(doc(db, 'privateCloud/owner'), { uid: owner, writerKey: key }); await setDoc(doc(db, 'privateCloud/agent'), { uid: agent, ownerUid: owner });
  await setDoc(doc(db, base, 'habits', 'habit'), { revision: 3, deleted: false, data: { id: '1', targetDurationMs: '2400000' } });
  await setDoc(doc(db, base, 'proposals', 'proposal'), proposal);
}); });
afterAll(async () => { await env?.cleanup(); });
it('only the agent publishes benefits to the private owner dashboard', async () => {
  const path = base + '/reports/student-benefits';
  const report = { id:'student-benefits', date:'2026-12-24', rulesVersion:'fixed-step-v1',
    summary:'Beneficios', proposalIds:[], payload:readFileSync('src/beneficios.json','utf8'), generatedAt:serverTimestamp() };
  const ref = (uid:string) => doc(env.authenticatedContext(uid).firestore(),path);
  await assertSucceeds(setDoc(ref(agent),report));
  await assertSucceeds(getDoc(ref(owner)));
  await assertFails(setDoc(ref(owner),report));
  await assertFails(getDoc(ref('stranger')));
  await assertFails(getDoc(doc(env.unauthenticatedContext().firestore(),path)));
});
it('catalog identity is restricted to the active dataset, metadata and single catalog document', async () => {
  const publisher = 'catalog-only';
  await env.withSecurityRulesDisabled(async c => {
    const db = c.firestore();
    await setDoc(doc(db, 'privateCloud/catalogAgent'), { uid:publisher, ownerUid:owner });
    await setDoc(doc(db, `users/${owner}/meta/sync`), { datasetId:'dataset', lastCompletedAt:Timestamp.now() });
  });
  const db = env.authenticatedContext(publisher).firestore();
  const target = doc(db, base, 'reports', 'student-benefits');
  const report = () => ({ id:'student-benefits', date:'2026-12-24', rulesVersion:'fixed-step-v1', summary:'Beneficios', proposalIds:[], payload:'{}', generatedAt:serverTimestamp() });
  await assertSucceeds(getDoc(doc(db, `users/${owner}/meta/sync`)));
  await assertSucceeds(setDoc(target, report()));
  await assertSucceeds(getDoc(target));
  await assertFails(getDocs(collection(db, base, 'reports')));
  await assertFails(getDoc(doc(db, base, 'habits', 'habit')));
  await assertFails(getDocs(collection(db, base, 'transactions')));
  await assertFails(getDoc(doc(db, base, 'proposals', 'proposal')));
  await assertFails(getDoc(doc(db, base, 'reports', 'weekly')));
  await assertFails(getDoc(doc(db, base, 'journal_entries', 'private')));
  await assertFails(getDoc(doc(db, base, 'accounts', 'account')));
  await assertFails(getDoc(doc(db, base, 'mood_entries', 'mood')));
  await assertFails(getDoc(doc(db, 'privateCloud/owner')));
  await assertFails(getDoc(doc(db, 'privateCloud/agent')));
  await assertFails(getDoc(doc(db, 'privateCloud/catalogAgent')));
  await assertFails(getDoc(doc(db, 'users/another-owner/meta/sync')));
  await assertFails(getDoc(doc(db, `users/${owner}/datasets/old/reports/student-benefits`)));
  await assertFails(setDoc(doc(db, base, 'reports', 'weekly'), report()));
  await assertFails(setDoc(doc(db, base, 'agentState', 'current'), { status:'forbidden' }));
  await assertFails(updateDoc(doc(db, base, 'proposals', 'proposal'), { status:'approved' }));
  await assertFails(setDoc(doc(db, `users/${owner}/datasets/old/reports/student-benefits`), report()));
  await assertFails(setDoc(target, {...report(), proposalIds:['private']}));
  await assertFails(setDoc(target, {...report(), extra:'private'}));
  await assertFails(setDoc(target, {...report(), payload:'x'.repeat(300001)}));
  await assertFails(setDoc(target, {...report(), generatedAt:Timestamp.now()}));
  await assertFails(setDoc(doc(db, `users/${owner}/meta/sync`), {datasetId:'old'}));
  await assertFails(deleteDoc(target));
  await env.withSecurityRulesDisabled(c => setDoc(doc(c.firestore(), `users/${owner}/meta/sync`), {datasetId:'new-dataset', lastCompletedAt:Timestamp.now()}));
  await assertFails(getDoc(target));
  await assertFails(setDoc(target, report()));
});
it('the catalog authorization document is required and cannot authorize a stranger', async () => {
  const db = env.authenticatedContext('catalog-only').firestore();
  const report = { id:'student-benefits', date:'2026-12-24', rulesVersion:'fixed-step-v1', summary:'Beneficios', proposalIds:[], payload:'{}', generatedAt:serverTimestamp() };
  await assertFails(getDoc(doc(db, `users/${owner}/meta/sync`)));
  await assertFails(setDoc(doc(db, base, 'reports', 'student-benefits'), report));
  await assertFails(setDoc(doc(db, 'privateCloud/catalogAgent'), { uid:'catalog-only', ownerUid:owner }));
  await env.withSecurityRulesDisabled(async c => {
    await setDoc(doc(c.firestore(), 'privateCloud/catalogAgent'), {uid:'another-agent',ownerUid:owner});
  });
  await assertFails(setDoc(doc(db, base, 'reports', 'student-benefits'), report));
});
it('the separate catalog agent must belong to the real owner and must not reuse the reports identity', async () => {
  const publisher = 'catalog-only';
  const db = env.authenticatedContext(publisher).firestore();
  const meta = `users/${owner}/meta/sync`;
  const fakeMeta = 'users/another-owner/meta/sync';
  await env.withSecurityRulesDisabled(async c => {
    const admin = c.firestore();
    await setDoc(doc(admin, meta), {datasetId:'dataset'});
    await setDoc(doc(admin, fakeMeta), {datasetId:'dataset'});
    await setDoc(doc(admin, 'privateCloud/catalogAgent'), {uid:publisher,ownerUid:'another-owner'});
  });
  await assertFails(getDoc(doc(db, fakeMeta)));
  await assertFails(getDoc(doc(db, meta)));
  await env.withSecurityRulesDisabled(async c => {
    const admin = c.firestore();
    await setDoc(doc(admin, 'privateCloud/catalogAgent'), {uid:publisher,ownerUid:owner});
    await setDoc(doc(admin, 'privateCloud/agent'), {uid:publisher,ownerUid:'another-owner'});
  });
  await assertFails(getDoc(doc(db, meta)));
  await env.withSecurityRulesDisabled(c => deleteDoc(doc(c.firestore(), 'privateCloud/agent')));
  await assertSucceeds(getDoc(doc(db, meta)));
  await env.withSecurityRulesDisabled(c => deleteDoc(doc(c.firestore(), 'privateCloud/owner')));
  await assertFails(getDoc(doc(db, meta)));
});
async function approve(extra: Record<string, unknown> = {}) {
  const db = env.authenticatedContext(owner).firestore(), batch = writeBatch(db);
  batch.update(doc(db, base, 'proposals', 'proposal'), { status: 'approved' });
  batch.set(doc(db, base, 'decisions', 'proposal'), { proposalId: 'proposal', decision: 'approved', decidedBy: owner, decidedAt: serverTimestamp() });
  batch.set(doc(db, base, 'commands', 'proposal'), { ...command(), ...extra }); return batch.commit();
}
describe('assistant approval boundaries', () => {
  it('accepts atomic owner approval and denies repetition', async () => { await assertSucceeds(approve()); await assertFails(approve()); });
  it('denies unauthenticated access and agent approval', async () => { await assertFails(getDoc(doc(env.unauthenticatedContext().firestore(), base, 'proposals', 'proposal'))); await assertFails(updateDoc(doc(env.authenticatedContext(agent).firestore(), base, 'proposals', 'proposal'), { status: 'approved' })); });
  it('denies forged commands and targets above cap', async () => { await assertFails(setDoc(doc(env.authenticatedContext(owner).firestore(), base, 'commands', 'proposal'), command())); await assertFails(approve({ targetDurationMs: 3660000 })); });
  it('denies stale habit revision', async () => { await env.withSecurityRulesDisabled(c => updateDoc(doc(c.firestore(), base, 'habits', 'habit'), { revision: 4 })); await assertFails(approve()); });
  it('agent can read metadata but not journal text or writer secrets', async () => { const db = env.authenticatedContext(agent).firestore(); await assertSucceeds(getDocs(collection(db, base, 'journal_metrics'))); await assertFails(getDocs(collection(db, base, 'journal_entries'))); await assertFails(getDoc(doc(db, 'privateCloud/owner'))); });
  it('only Android proof can acknowledge application', async () => { await approve(); const db = env.authenticatedContext(owner).firestore(); await assertFails(updateDoc(doc(db, base, 'commands', 'proposal'), { status: 'applied', appliedAt: serverTimestamp(), writeToken: 'missing' })); const batch = writeBatch(db), token = randomUUID(); batch.set(doc(db, 'users', owner, 'writerProof', token), { key, at: serverTimestamp() }); batch.update(doc(db, base, 'commands', 'proposal'), { status: 'applied', appliedAt: serverTimestamp(), writeToken: token }); await assertSucceeds(batch.commit()); });
});
