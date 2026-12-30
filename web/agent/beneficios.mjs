import { readFileSync, writeFileSync, existsSync, renameSync, mkdirSync } from 'node:fs';
import { resolve } from 'node:path';
import { execFileSync } from 'node:child_process';
import assert from 'node:assert/strict';
const root=resolve(import.meta.dirname,'../..');
const source=resolve(root,'web/src/beneficios.json');
const mobile=resolve(root,'app/src/main/assets/beneficios.json');
const raw=readFileSync(source,'utf8');
const data=JSON.parse(raw);
assert(/^\d{4}-\d\d-\d\d$/.test(data.date) && data.offers.length && Array.isArray(data.reports));
const valid=x=>typeof x==='string' && x.trim().length>0;
for(const row of data.offers) {
  assert(row.length===4 && row.every(valid) && new URL(row[3]).protocol==='https:');
}
let prev='9999-99';
for(const {month,plus,minus} of data.reports){
  assert(/^\d{4}-\d\d$/.test(month) && month<prev && month<=data.date.slice(0,7));
  assert(Array.isArray(plus) && Array.isArray(minus) && plus.length+minus.length && [...plus,...minus].every(valid));
  prev=month;
}
assert(Buffer.byteLength(raw)<=300000 && data.offers.length<=100);
if(process.argv.includes('--check')){
  assert.deepEqual(JSON.parse(readFileSync(mobile,'utf8')),data);
  console.log('Catálogos verificados',data.offers.length,data.reports.length);
  process.exit(0);
}
const history=resolve(root,'docs/assistant/beneficios');
mkdirSync(history,{recursive:true});
const file=resolve(history,data.date.slice(0,7)+'.json');
if(existsSync(file)) assert.deepEqual(JSON.parse(readFileSync(file,'utf8')),data,'Ya existe un cierre distinto para este mes');
else writeFileSync(file,raw,{flag:'wx'});
writeFileSync(mobile+'.tmp',raw);
renameSync(mobile+'.tmp',mobile);
if(existsSync(resolve(root,'web/agent-state/catalog-onboarding/local-health.json')) || existsSync(resolve(import.meta.dirname,'config.json')) || process.env.TRACKMASTER_CONFIG){
  try {
    execFileSync(process.execPath,['agent/entregar-beneficios.mjs','--force'],{cwd:resolve(root,'web'),stdio:'inherit',timeout:100000});
  } catch { console.warn('Entrega por Firebase pendiente.'); process.exitCode=1; }
} else console.warn('Firebase pendiente de configuración.');
if(process.platform==='win32'){
  const adb=resolve(process.env.LOCALAPPDATA,'Android/Sdk/platform-tools/adb.exe');
  const run=(args,input)=>execFileSync(adb,['-d',...args],{input,timeout:15000,windowsHide:true});
  try {
    const app=['run-as','com.trackermaster.app'];
    run(['exec-in',...app,'tee','files/beneficios.tmp'],Buffer.from(raw));
    assert.equal(run(['exec-out',...app,'cat','files/beneficios.tmp']).toString(),raw);
    run(['shell',...app,'mv','files/beneficios.tmp','files/beneficios.json']);
    console.log('Entrega USB verificada.');
  } catch { console.warn('USB pendiente. Conecta un único teléfono autorizado con la app de desarrollo.'); }
}
