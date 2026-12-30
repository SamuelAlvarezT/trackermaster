// A deliberately small cloud runner. No personal-record queries or model APIs.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { initializeApp, deleteApp } from 'firebase/app';
import { getAuth, signInWithEmailAndPassword } from 'firebase/auth';
import { getFirestore, doc, getDoc, runTransaction, serverTimestamp, terminate } from 'firebase/firestore';

const id = v => typeof v === 'string' && /^[A-Za-z0-9_-]{1,200}$/.test(v);
const date = v => typeof v === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(v) && !Number.isNaN(Date.parse(v)) && new Date(v).toISOString().slice(0,10) === v;
const secretString = v => typeof v === 'string' && v.length > 0 && v.length <= 4096;
export function parseSettings(env) {
  const cfg = JSON.parse(env.TRACKMASTER_CONFIG_JSON || '{}');
  const auth = JSON.parse(env.TRACKMASTER_FIREBASE_CATALOG_JSON || '{}');
  const f = cfg.firebase ?? {};
  if (!id(cfg.ownerUid) || !id(cfg.catalogAgentUid) || cfg.ownerUid === cfg.catalogAgentUid ||
      !id(f.projectId) || !secretString(f.apiKey) || !secretString(f.appId) ||
      f.authDomain !== `${f.projectId}.firebaseapp.com` ||
      !secretString(auth.email) || !auth.email.includes('@') || !secretString(auth.password)) throw Error('settings');
  // No owner credentials, Gemini keys, model settings or alternate endpoints.
  if (Object.keys(auth).some(k => !['email','password'].includes(k)) ||
      Object.keys(cfg).some(k => !['ownerUid','catalogAgentUid','firebase'].includes(k))) throw Error('settings');
  return { ownerUid:cfg.ownerUid, catalogAgentUid:cfg.catalogAgentUid,
    firebase:{apiKey:f.apiKey,authDomain:f.authDomain,projectId:f.projectId,appId:f.appId},
    credentials:{email:auth.email,password:auth.password} };
}

export function parseCatalog(payload) {
  if (Buffer.byteLength(payload) > 300_000) throw Error('catalog');
  const x = JSON.parse(payload);
  if (!date(x.date) || !Array.isArray(x.offers) || x.offers.length < 1 || x.offers.length > 100 ||
      !x.offers.every(row => Array.isArray(row) && row.length === 4 && row.every(v => typeof v === 'string') && row[3].startsWith('https://')) ||
      !Array.isArray(x.reports)) throw Error('catalog');
  return x;
}

export async function runCloudJob(mode, settings, payload, backend, now = Date.now()) {
  if (!['health','benefits'].includes(mode)) throw Error('mode');
  const catalog = parseCatalog(payload);
  const uid = await backend.authenticate(settings.credentials);
  if (uid !== settings.catalogAgentUid || uid === settings.ownerUid) throw Error('identity');
  const meta = await backend.metadata(settings.ownerUid);
  if (!meta || !id(meta.datasetId)) throw Error('dataset');
  const completed = meta.lastCompletedAt?.toMillis?.();
  const fresh = Number.isFinite(completed) && completed <= now + 300000 && now - completed < 86400000;
  const ref = `users/${settings.ownerUid}/datasets/${meta.datasetId}/reports/student-benefits`;
  const current = await backend.catalog(ref);
  let matches = current?.payload === payload, published = false;
  if (mode === 'benefits' && !matches) {
    if (!fresh) return {connected:true,fresh:false,catalogMatches:false,published:false,status:'stale-sync'};
    published = await backend.publish(ref, prior => {
      if (prior && (!date(prior.date) || prior.date > catalog.date)) throw Error('newer-or-invalid-catalog');
      if (prior?.payload === payload) return null;
      return {id:'student-benefits',date:catalog.date,payload,proposalIds:[],rulesVersion:'fixed-step-v1',summary:`Beneficios estudiantiles — ${catalog.date}`};
    });
    matches = (await backend.catalog(ref))?.payload === payload;
    if (!matches) throw Error('delivery');
  }
  // No UID, dataset, credentials, or payload in the job log.
  return {connected:true,fresh,catalogMatches:matches,published,status:matches?(fresh?'ok':'stale-sync'):'catalog-differs'};
}

export async function main(env=process.env, mode=process.argv[2]) {
  let app, db;
  try {
    if (!['health','benefits'].includes(mode) || env.TRACKMASTER_ZERO_COST_CONFIRMED !== 'YES') throw Error('confirmation');
    const settings = parseSettings(env);
    const payload = readFileSync(new URL('../src/beneficios.json',import.meta.url),'utf8');
    parseCatalog(payload);
    app = initializeApp(settings.firebase);
    db = getFirestore(app);
    const backend = {
      authenticate:async ({email,password}) => (await signInWithEmailAndPassword(getAuth(app),email,password)).user.uid,
      metadata:async owner => (await getDoc(doc(db,'users',owner,'meta','sync'))).data(),
      catalog:async path => (await getDoc(doc(db,path))).data(),
      publish:async (path,transform) => runTransaction(db,async tx => {
        const target = doc(db,path);
        const next = transform((await tx.get(target)).data());
        if (next) tx.set(target,{...next,generatedAt:serverTimestamp()});
        return Boolean(next);
      },{maxAttempts:2})
    };
    const result = await runCloudJob(mode,settings,payload,backend);
    console.log(JSON.stringify(result));
    return result.status === 'ok'?0:2;
  } catch (e) {
    const allowed = ['settings','catalog','mode','identity','dataset','newer-or-invalid-catalog','delivery','confirmation'];
    console.error(`TrackMaster cloud: ${allowed.includes(e?.message)?e.message:'firebase-or-network-error'}`);
    return 1;
  } finally {
    if (db) await terminate(db).catch(()=>{});
    if (app) await deleteApp(app).catch(()=>{});
  }
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) process.exitCode = await main();
