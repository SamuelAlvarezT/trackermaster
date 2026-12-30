// Uses the dedicated catalog credentials under the Windows user's DPAPI.
// No access to the personal agent configuration or credentials.
import { readFileSync, writeFileSync, renameSync } from 'node:fs';
import { resolve } from 'node:path';
import { execFileSync } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { pathToFileURL } from 'node:url';
import { main as catalogJob, parseSettings } from '../deploy/cloud-job.mjs';

const web = resolve(import.meta.dirname, '..');
const dir = resolve(web, 'agent-state/catalog-onboarding');
export const localMarker = resolve(dir, 'local-health.json');
const credentialFile = resolve(dir, 'catalog.dpapi');
const project = 'trackmaster-a3212';
const repo = 'SamuelAlvarezT/trackmaster-catalog';
const names = ['TRACKMASTER_CONFIG_JSON','TRACKMASTER_FIREBASE_CATALOG_JSON'];
const digest = data => createHash('sha256').update(data).digest('hex');
const decrypt = "$ErrorActionPreference='Stop'; Add-Type -AssemblyName System.Security; $x=[Convert]::FromBase64String([Console]::In.ReadToEnd()); $y=[Security.Cryptography.ProtectedData]::Unprotect($x,$null,[Security.Cryptography.DataProtectionScope]::CurrentUser); [Console]::Out.Write([Convert]::ToBase64String($y))";

export function localEnvironment(dotenv, state, receipt) {
  const v = {};
  for (const line of dotenv.split(/\r?\n/)) {
    const m = line.match(/^VITE_([A-Z0-9_]+)=(.*)$/);
    if (m) v[m[1]] = m[2].trim().replace(/^(["'])(.*)\1$/,'$2');
  }
  if (receipt.project !== project || receipt.repo !== repo || receipt.catalogIdentityVerified !== true ||
      !Array.isArray(receipt.secretNamesVerified) || names.some(n=>!receipt.secretNamesVerified.includes(n)) ||
      state.project !== project || state.repo !== repo || v.FIREBASE_PROJECT_ID !== project ||
      state.ownerUid !== v.OWNER_UID || !Array.isArray(state.uploaded) || names.some(n=>!state.uploaded.includes(n))) throw Error('local-settings');
  const env = {
    TRACKMASTER_ZERO_COST_CONFIRMED:'YES',
    TRACKMASTER_CONFIG_JSON:JSON.stringify({ownerUid:state.ownerUid,catalogAgentUid:state.uid,
      firebase:{projectId:project,authDomain:v.FIREBASE_AUTH_DOMAIN,apiKey:v.FIREBASE_API_KEY,appId:v.FIREBASE_APP_ID}}),
    TRACKMASTER_FIREBASE_CATALOG_JSON:JSON.stringify({email:state.email,password:state.password})
  };
  parseSettings(env);
  return env;
}

export function markerValid(marker, encrypted) {
  return marker?.project===project && marker?.repo===repo && marker?.verified===true &&
    marker?.credentialDigest===digest(encrypted);
}

export async function localJob(mode) {
  if (!['health','benefits'].includes(mode)) throw Error('mode');
  const encrypted = readFileSync(credentialFile,'ascii');
  if(mode==='benefits'&&!markerValid(JSON.parse(readFileSync(localMarker,'utf8').replace(/^\uFEFF/,'')),encrypted)) throw Error('local-verification-required');
  // Keep the decrypted content in process memory and capture all subprocess output.
  const b64 = execFileSync('powershell.exe',['-NoProfile','-NonInteractive','-Command',decrypt],{
    input:encrypted,encoding:'utf8',windowsHide:true,stdio:['pipe','pipe','pipe'],timeout:15000
  }).trim();
  const state = JSON.parse(Buffer.from(b64,'base64').toString('utf8'));
  const receipt = JSON.parse(readFileSync(resolve(dir,'receipt.json'),'utf8').replace(/^\uFEFF/,''));
  const env = localEnvironment(readFileSync(resolve(web,'.env.local'),'utf8'),state,receipt);
  const result = await catalogJob(env,mode);
  if(result===0&&mode==='health') {
    const marker={project,repo,verified:true,credentialDigest:digest(encrypted),verifiedAt:new Date().toISOString()};
    const temp=localMarker+'.'+randomBytes(6).toString('hex')+'.tmp';
    writeFileSync(temp,JSON.stringify(marker,null,2),{flag:'wx'});
    renameSync(temp,localMarker);
    console.log('PUBLICADOR LOCAL EXCLUSIVO VALIDADO. Los reintentos usaran solo esta identidad.');
  }
  return result;
}
if(process.argv[1]&&pathToFileURL(resolve(process.argv[1])).href===import.meta.url){
  try {process.exitCode=await localJob(process.argv[2]);}
  catch {console.error('TrackMaster: verificacion local del catalogo no completada. No se usaron credenciales del agente personal.');process.exitCode=1;}
}
