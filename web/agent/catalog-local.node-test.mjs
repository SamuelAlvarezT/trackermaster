import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {localEnvironment,markerValid} from './catalog-local.mjs';
import {parseSettings} from '../deploy/cloud-job.mjs';
const project='trackmaster-a3212',repo='SamuelAlvarezT/trackmaster-catalog';
const names=['TRACKMASTER_CONFIG_JSON','TRACKMASTER_FIREBASE_CATALOG_JSON'];
const env=`VITE_FIREBASE_PROJECT_ID=${project}\nVITE_OWNER_UID=owner-test\nVITE_FIREBASE_AUTH_DOMAIN=${project}.firebaseapp.com\nVITE_FIREBASE_API_KEY=fake\nVITE_FIREBASE_APP_ID=fake-app\nVITE_OTHER=DO-NOT-INCLUDE`;
const state={project,repo,ownerUid:'owner-test',uid:'catalog-test',email:'agent@example.test',password:'dummy',uploaded:names};
const receipt={project,repo,catalogIdentityVerified:true,secretNamesVerified:names};
test('uses only the dedicated catalog credentials and settings',()=>{
  const result=localEnvironment(env,state,receipt),parsed=parseSettings(result);
  assert.equal(parsed.catalogAgentUid,'catalog-test');assert.equal(parsed.ownerUid,'owner-test');
  assert.doesNotMatch(JSON.stringify(result),/DO-NOT-INCLUDE|geminiKey|agentUid/);
});
test('rejects owner identity, wrong owner, project and absent verified setup',()=>{
  assert.throws(()=>localEnvironment(env,{...state,uid:'owner-test'},receipt));
  assert.throws(()=>localEnvironment(env,{...state,ownerUid:'other'},receipt));
  assert.throws(()=>localEnvironment(env,{...state,project:'other'},receipt));
  assert.throws(()=>localEnvironment(env,state,{...receipt,catalogIdentityVerified:false}));
  assert.throws(()=>localEnvironment(env,{...state,uploaded:[]},receipt));
});
test('the activation marker is tied to the verified encrypted credential file',()=>{
  const encrypted='encrypted-fixture';
  const marker={project,repo,verified:true,credentialDigest:createHash('sha256').update(encrypted).digest('hex')};
  assert.equal(markerValid(marker,encrypted),true);
  assert.equal(markerValid(marker,'changed'),false);
  assert.equal(markerValid({...marker,verified:false},encrypted),false);
  assert.equal(markerValid(null,encrypted),false);
});
