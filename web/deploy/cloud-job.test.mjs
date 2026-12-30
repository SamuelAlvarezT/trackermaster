import test from 'node:test';
import assert from 'node:assert/strict';
import { parseSettings, parseCatalog, runCloudJob, main } from './cloud-job.mjs';
const fake = {
  TRACKMASTER_CONFIG_JSON: JSON.stringify({ownerUid:'owner',catalogAgentUid:'agent',firebase:{projectId:'demo',authDomain:'demo.firebaseapp.com',apiKey:'fake',appId:'fake'}}),
  TRACKMASTER_FIREBASE_CATALOG_JSON: JSON.stringify({email:'agent@example.test',password:'NOT-REAL'})
};
const payload = JSON.stringify({date:'2026-12-24',offers:[['Vendor','Offer','Description','https://example.test']],reports:[]});
const cfg = parseSettings(fake);
const now = Date.parse('2026-12-24T12:00Z');
function adapter({uid='agent',fresh=true,prior}={}) {
  let current=prior, writes=0, reads=0;
  return { authenticate:async()=>uid, metadata:async()=>({datasetId:'dataset',lastCompletedAt:{toMillis:()=>now-(fresh?1000:90000000)}}),
    catalog:async path=>{assert.equal(path,'users/owner/datasets/dataset/reports/student-benefits');reads++;return current;},
    publish:async (path,fn)=>{assert.equal(path,'users/owner/datasets/dataset/reports/student-benefits');const value=fn(current);if(value){current=value;writes++;}return Boolean(value);},
    writes:()=>writes, reads:()=>reads, current:()=>current };
}
test('rejects owner, extras and invalid auth domains',()=>{
  assert.throws(()=>parseSettings({...fake,TRACKMASTER_CONFIG_JSON:fake.TRACKMASTER_CONFIG_JSON.replace('"catalogAgentUid":"agent"','"catalogAgentUid":"owner"')}));
  assert.throws(()=>parseSettings({...fake,TRACKMASTER_CONFIG_JSON:fake.TRACKMASTER_CONFIG_JSON.replace('catalogAgentUid','agentUid')}));
  assert.throws(()=>parseSettings({...fake,TRACKMASTER_FIREBASE_CATALOG_JSON:'{"email":"a@b","password":"x","geminiKey":"x"}'}));
  assert.throws(()=>parseSettings({...fake,TRACKMASTER_CONFIG_JSON:fake.TRACKMASTER_CONFIG_JSON.replace('demo.firebaseapp.com','evil.test')}));
});
test('health is read-only and returns no identifiers',async()=>{
  const a=adapter({prior:{payload,date:'2026-12-24'}});
  const x=await runCloudJob('health',cfg,payload,a,now);
  assert.equal(x.status,'ok');assert.equal(a.writes(),0);assert.equal(a.reads(),1);
  assert.doesNotMatch(JSON.stringify(x),/owner|dataset|NOT-REAL|example.test/);
});
test('publishes once, verifies, and never replaces a later catalog',async()=>{
  const a=adapter();
  const first=await runCloudJob('benefits',cfg,payload,a,now);assert.equal(first.status,'ok');assert.equal(first.published,true);assert.equal(a.writes(),1);
  const repeat=await runCloudJob('benefits',cfg,payload,a,now);assert.equal(repeat.published,false);assert.equal(a.writes(),1);
  const newer=adapter({prior:{date:'2026-12-25',payload:'other'}});
  await assert.rejects(runCloudJob('benefits',cfg,payload,newer,now),/newer-or-invalid/);assert.equal(newer.writes(),0);
});
test('stale sync and identity failures prevent writes',async()=>{
  const stale=adapter({fresh:false});assert.equal((await runCloudJob('benefits',cfg,payload,stale,now)).status,'stale-sync');assert.equal(stale.writes(),0);
  const wrong=adapter({uid:'owner'});await assert.rejects(runCloudJob('benefits',cfg,payload,wrong,now),/identity/);assert.equal(wrong.reads(),0);
});
test('rejects unapproved modes, malformed catalog and no free-plan confirmation',async()=>{
  await assert.rejects(runCloudJob('run-due',cfg,payload,adapter(),now),/mode/);
  assert.throws(()=>parseCatalog('{"date":"2026-02-30","offers":[],"reports":[]}'));
  assert.equal(await main({},'health'),1);
});
