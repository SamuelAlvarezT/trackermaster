// Owner's interactive Windows session only. No credentials on the command line, logs or Git.
const fs = require('node:fs');
const path = require('node:path');
const { spawnSync } = require('node:child_process');
const { randomBytes, createHash } = require('node:crypto');
const assert = require('node:assert/strict');
const readline = require('node:readline/promises');
const root = path.resolve(__dirname, '../..');
const web = path.join(root, 'web');
const project = 'trackmaster-a3212';
const repo = 'SamuelAlvarezT/trackmaster-catalog';
const candidateSHA = '288793d6e7859184c291eafb3af8bdb2a9499df12f72351fbd15e64a7f2a0ea7';
const targetSecrets = ['TRACKMASTER_CONFIG_JSON','TRACKMASTER_FIREBASE_CATALOG_JSON'];
const expected = {
  'package.json':'package.json','package-lock.json':'package-lock.json',
  'deploy/cloud-job.mjs':'deploy/cloud-job.mjs','deploy/cloud-job.test.mjs':'deploy/cloud-job.test.mjs',
  'src/beneficios.json':'src/beneficios.json','.github/workflows/trackmaster-agent.yml':'deploy/github-agent.yml.example'
};
const dir = path.join(web,'agent-state','catalog-onboarding');
const statePath = path.join(dir,'catalog.dpapi');
const receiptPath = path.join(dir,'receipt.json');
const sha = b=>createHash('sha256').update(b).digest('hex');
const sameSource = (a,b)=>a.replace(/\r\n/g,'\n').trimEnd()===b.replace(/\r\n/g,'\n').trimEnd();
const uid = v=>typeof v==='string'&&/^[A-Za-z0-9_-]{1,200}$/.test(v);
const emailValid = v=>typeof v==='string'&&/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(v)&&v.length<=254;
let phase = 'local';
const env = {...process.env};
delete env.GH_TOKEN; delete env.GITHUB_TOKEN; delete env.GH_ENTERPRISE_TOKEN; delete env.FIREBASE_TOKEN;
env.GH_PROMPT_DISABLED='1';
env.GH_HOST='github.com';
function fail(code){throw Error(code);}
function localSettings(){
  const values={};
  for(const line of fs.readFileSync(path.join(web,'.env.local'),'utf8').split(/\r?\n/)){
    const m=line.match(/^VITE_([A-Z0-9_]+)=(.*)$/);
    if(m) values[m[1]]=m[2].trim().replace(/^(["'])(.*)\1$/,'$2');
  }
  const f={projectId:values.FIREBASE_PROJECT_ID,authDomain:values.FIREBASE_AUTH_DOMAIN,apiKey:values.FIREBASE_API_KEY,appId:values.FIREBASE_APP_ID};
  if(f.projectId!==project||f.authDomain!==`${project}.firebaseapp.com`||!f.apiKey||!f.appId||!uid(values.OWNER_UID)) fail('LOCAL_CONFIG_INVALID');
  return {firebase:f,ownerUid:values.OWNER_UID};
}
const ghPath=path.join(process.env.ProgramFiles||'C:\\Program Files','GitHub CLI','gh.exe');
function gh(args,input){
  const r=spawnSync(ghPath,args,{cwd:root,env,input,encoding:'utf8',stdio:['pipe','pipe','pipe'],windowsHide:true,maxBuffer:8*1024*1024});
  if(r.error||r.status!==0) fail('GITHUB_CLI_FAILED');
  return r.stdout;
}
function repoCheck(){
  phase='github-repository';
  const r=JSON.parse(gh(['repo','view',repo,'--json','nameWithOwner,isPrivate,viewerPermission,defaultBranchRef']));
  if(r.nameWithOwner?.toLowerCase()!==repo.toLowerCase()||!r.isPrivate||r.viewerPermission!=='ADMIN'||r.defaultBranchRef?.name!=='main') fail('REPOSITORY_NOT_APPROVED');
  const commit=gh(['api',`repos/${repo}/git/ref/heads/main`,'--jq','.object.sha']).trim();
  if(!/^[a-f0-9]{40}$/.test(commit)) fail('REPOSITORY_CONTENT_CHANGED');
  const treeSha=gh(['api',`repos/${repo}/git/commits/${commit}`,'--jq','.tree.sha']).trim();
  if(!/^[a-f0-9]{40}$/.test(treeSha))fail('REPOSITORY_CONTENT_CHANGED');
  const tree=JSON.parse(gh(['api',`repos/${repo}/git/trees/${treeSha}?recursive=1`]));
  const blobs=tree.tree?.filter(x=>x.type==='blob').map(x=>x.path)||[];
  if(tree.truncated||blobs.length!==Object.keys(expected).length||blobs.some(x=>!Object.hasOwn(expected,x))||tree.tree?.some(x=>!['blob','tree'].includes(x.type)||(x.type==='blob'&&!['100644','100755'].includes(x.mode)))) fail('REPOSITORY_CONTENT_CHANGED');
  for(const [remote,local] of Object.entries(expected)){
    const x=JSON.parse(gh(['api',`repos/${repo}/contents/${remote}?ref=${commit}`]));
    if(x.encoding!=='base64'||!sameSource(Buffer.from(x.content,'base64').toString('utf8'),fs.readFileSync(path.join(web,local),'utf8'))) fail('REPOSITORY_CONTENT_CHANGED');
  }
  if(gh(['api',`repos/${repo}/actions/variables/TRACKMASTER_ZERO_COST_CONFIRMED`,'--jq','.value']).trim()!=='YES') fail('COST_CONFIRMATION_MISSING');
  return commit;
}
function listSecrets(){return JSON.parse(gh(['secret','list','--repo',repo,'--app','actions','--json','name'])).map(x=>x.name);}
const dpProtect = "$ErrorActionPreference='Stop'; Add-Type -AssemblyName System.Security; $x=[Convert]::FromBase64String([Console]::In.ReadToEnd()); $y=[Security.Cryptography.ProtectedData]::Protect($x,$null,[Security.Cryptography.DataProtectionScope]::CurrentUser); [Console]::Out.Write([Convert]::ToBase64String($y))";
const dpUnprotect = "$ErrorActionPreference='Stop'; Add-Type -AssemblyName System.Security; $x=[Convert]::FromBase64String([Console]::In.ReadToEnd()); $y=[Security.Cryptography.ProtectedData]::Unprotect($x,$null,[Security.Cryptography.DataProtectionScope]::CurrentUser); [Console]::Out.Write([Convert]::ToBase64String($y))";
function dpapi(command,input){
  const r=spawnSync('powershell.exe',['-NoProfile','-NonInteractive','-Command',command],{input,encoding:'utf8',stdio:['pipe','pipe','pipe'],windowsHide:true});
  if(r.error||r.status!==0||!/^[A-Za-z0-9+/=]+$/.test(r.stdout.trim())) fail('LOCAL_ENCRYPTION_FAILED');
  return r.stdout.trim();
}
function saveState(state){
  fs.mkdirSync(dir,{recursive:true});
  const encrypted=dpapi(dpProtect,Buffer.from(JSON.stringify(state),'utf8').toString('base64'));
  const temp=statePath+'.'+randomBytes(8).toString('hex')+'.tmp';
  fs.writeFileSync(temp,encrypted,{flag:'wx',encoding:'ascii'});
  fs.renameSync(temp,statePath);
}
function loadState(){
  if(!fs.existsSync(statePath))return null;
  return JSON.parse(Buffer.from(dpapi(dpUnprotect,fs.readFileSync(statePath,'ascii')),'base64').toString('utf8'));
}
async function apiFetch(url,{method='GET',body,token,allowed=[]}={}){
  const u=new URL(url);
  if(!['https://firestore.googleapis.com','https://identitytoolkit.googleapis.com'].includes(u.origin)) fail('UNEXPECTED_ENDPOINT');
  const response=await fetch(u,{method,redirect:'error',headers:{...(token?{Authorization:`Bearer ${token}`} : {}),...(body?{'Content-Type':'application/json'}:{})},...(body?{body:JSON.stringify(body)}:{}),signal:AbortSignal.timeout(25000)});
  const data=await response.json();
  if(!response.ok&&!allowed.includes(response.status)) fail(`HTTP_${response.status}`);
  return {status:response.status,data};
}
async function main(){
  if(process.argv[2]==='--self-test'){
    assert.equal(sameSource('x\r\ny\n','x\ny'),true);assert.equal(sameSource('x','y'),false);
    assert.equal(uid('catalog_123'),true);assert.equal(emailValid('owner+catalog@example.com'),true);
    assert.equal(emailValid('bad'),false);assert.equal(Object.keys(expected).length,6);
    assert.equal(sha(fs.readFileSync(path.join(root,'firestore.rules'))),candidateSHA);
    console.log('7 comprobaciones locales aprobadas. No se utilizaron credenciales.');return;
  }
  if(process.argv[2]!=='--configure') fail('NOT_AUTHORIZED');
  if(sha(fs.readFileSync(path.join(root,'firestore.rules')))!==candidateSHA) fail('RULES_CHANGED');
  const config=localSettings();
  const commit=repoCheck();
  const secrets=listSecrets();
  let state=loadState();
  if(!state&&targetSecrets.some(x=>secrets.includes(x))) fail('EXISTING_GITHUB_SECRETS_STOPPED');
  if(state&&(state.project!==project||state.repo!==repo||state.ownerUid!==config.ownerUid||!emailValid(state.email)||typeof state.password!=='string'||!Array.isArray(state.uploaded))) fail('LOCAL_STATE_INVALID');
  console.log('Repositorio privado, seis archivos y confirmacion de costo verificados.');
  phase='firebase-session';
  delete process.env.FIREBASE_TOKEN;
  const sdk=require('node:module').createRequire(path.join(web,'package.json'));
  const origins=sdk('firebase-tools/lib/api');
  if(sdk('firebase-tools/package.json').version!=='15.32.1'||origins.rulesOrigin()!=='https://firebaserules.googleapis.com'||origins.googleOrigin()!=='https://www.googleapis.com'||origins.authOrigin()!=='https://accounts.google.com') fail('UNEXPECTED_FIREBASE_CLI');
  const account=sdk('firebase-tools/lib/auth').getProjectDefaultAccount(root);
  if(!account||!await sdk('firebase-tools/lib/requireAuth').requireAuth({...account,project,nonInteractive:true},true)) fail('FIREBASE_LOGIN_REQUIRED');
  const token=await sdk('firebase-tools/lib/apiv2').getAccessToken();
  const rules=sdk('firebase-tools/lib/gcp/rules');
  const release=(await rules.listAllReleases(project)).find(x=>x.name===`projects/${project}/releases/cloud.firestore`);
  if(!release?.rulesetName)fail('RULES_NOT_PUBLISHED');
  const active=await rules.getRulesetContent(release.rulesetName);
  if(active.length!==1||!sameSource(active[0].content,fs.readFileSync(path.join(root,'firestore.rules'),'utf8')))fail('RULES_NOT_PUBLISHED');
  phase='firebase-authorizations';
  const docs=`https://firestore.googleapis.com/v1/projects/${project}/databases/(default)/documents`;
  const getAuthDoc=async(name)=>{
    const x=await apiFetch(`${docs}/privateCloud/${name}?mask.fieldPaths=uid&mask.fieldPaths=ownerUid`,{token,allowed:[404]});
    if(x.status===404)return null;
    return {uid:x.data.fields?.uid?.stringValue,ownerUid:x.data.fields?.ownerUid?.stringValue};
  };
  const owner=await getAuthDoc('owner'), agent=await getAuthDoc('agent');
  let existing=await getAuthDoc('catalogAgent');
  if(owner?.uid!==config.ownerUid||!uid(agent?.uid)||agent.ownerUid!==owner.uid||owner.uid===agent.uid)fail('OWNER_OR_AGENT_MISMATCH');
  if(existing&&(!state||!uid(state.uid)||existing.uid!==state.uid||existing.ownerUid!==owner.uid))fail('EXISTING_CATALOG_AGENT_STOPPED');
  if(!state){
    phase='local-email';
    const ask=readline.createInterface({input:process.stdin,output:process.stdout});
    let email;
    try{email=(await ask.question('Correo exclusivo que controles (puede ser un alias +trackmaster-catalog; Enter cancela): ')).trim();}finally{ask.close();}
    if(!emailValid(email)||email.toLowerCase()===account.user?.email?.toLowerCase())fail('EMAIL_INVALID_OR_CANCELLED');
    state={project,repo,ownerUid:owner.uid,email,password:randomBytes(36).toString('base64url')+'aA2!',uid:null,uploaded:[]};
    saveState(state);
  }
  phase='firebase-catalog-account';
  const authEndpoint=(op)=>`https://identitytoolkit.googleapis.com/v1/accounts:${op}?key=${encodeURIComponent(config.firebase.apiKey)}`;
  const body={email:state.email,password:state.password,returnSecureToken:true};
  let authResult=await apiFetch(authEndpoint('signInWithPassword'),{method:'POST',body,allowed:[400]});
  if(authResult.status===400&&!state.uid&&!existing){
    authResult=await apiFetch(authEndpoint('signUp'),{method:'POST',body});
  }
  const agentUid=authResult.data.localId;
  if(authResult.status!==200||!uid(agentUid)||agentUid===owner.uid||agentUid===agent.uid||(state.uid&&state.uid!==agentUid))fail('CATALOG_IDENTITY_MISMATCH');
  state.uid=agentUid;saveState(state);
  phase='firebase-catalog-authorization';
  existing=await getAuthDoc('catalogAgent');
  if(existing&&(existing.uid!==agentUid||existing.ownerUid!==owner.uid))fail('EXISTING_CATALOG_AGENT_STOPPED');
  if(!existing){
    await apiFetch(`${docs}/privateCloud?documentId=catalogAgent`,{token,method:'POST',body:{fields:{uid:{stringValue:agentUid},ownerUid:{stringValue:owner.uid}}}});
  }
  existing=await getAuthDoc('catalogAgent');
  if(existing?.uid!==agentUid||existing.ownerUid!==owner.uid)fail('CATALOG_AUTHORIZATION_NOT_VERIFIED');
  console.log('Identidad exclusiva y documento catalogAgent verificados. No se modificaron owner ni agent.');
  phase='github-secrets-preflight';
  if(repoCheck()!==commit)fail('REPOSITORY_CHANGED_DURING_SETUP');
  const current=listSecrets();
  for(const name of targetSecrets){
    if(current.includes(name)&&!state.uploaded.includes(name))fail('EXISTING_GITHUB_SECRETS_STOPPED');
    if(state.uploaded.includes(name)&&!current.includes(name))fail('GITHUB_SECRET_MISSING_STOPPED');
  }
  const values={TRACKMASTER_CONFIG_JSON:JSON.stringify({ownerUid:owner.uid,catalogAgentUid:agentUid,firebase:config.firebase}),TRACKMASTER_FIREBASE_CATALOG_JSON:JSON.stringify({email:state.email,password:state.password})};
  for(const name of targetSecrets){
    if(state.uploaded.includes(name))continue;
    phase=`github-secret-${name}`;
    gh(['secret','set',name,'--app','actions','--repo',repo],values[name]);
    state.uploaded.push(name);saveState(state);
  }
  phase='verify-secret-names';
  const final=listSecrets();
  if(targetSecrets.some(x=>!final.includes(x)))fail('GITHUB_SECRETS_NOT_VERIFIED');
  fs.writeFileSync(receiptPath,JSON.stringify({project,repo,configuredAt:new Date().toISOString(),catalogIdentityVerified:true,secretNamesVerified:targetSecrets,healthRun:false},null,2));
  console.log('CATALOGO EXCLUSIVO Y SECRETOS DE GITHUB CONFIGURADOS Y VERIFICADOS.');
  console.log('Credenciales protegidas localmente con DPAPI. No se ejecuto publicacion de catalogo.');
}
main().catch(e=>{
  const code=typeof e?.message==='string'&&/^[A-Z0-9_]{3,80}$/.test(e.message)?e.message:'LOCAL_OR_NETWORK_ERROR';
  console.error('PROCESO NO CONFIRMADO:',code,'| Etapa:',phase);
  console.error('No compartas claves o contrasenas. Si hubo cambios parciales, conserva el archivo DPAPI y revisa el estado antes de repetir.');
  process.exitCode=1;
});
