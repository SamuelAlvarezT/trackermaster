import { intelligence, productionGeminiOptions } from './intelligence.ts';
import { scheduledPeriods } from './scheduled-periods.ts';
import { assertPilotDay, checkPilot } from './pilot.ts';
import { createHash } from 'node:crypto';
import { readFileSync, mkdirSync, writeFileSync, existsSync, unlinkSync, openSync, closeSync, renameSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { resolve } from 'node:path';
import { initializeApp, deleteApp, type FirebaseApp } from 'firebase/app';
import { getAuth, signInWithEmailAndPassword } from 'firebase/auth';
import { collection, doc, getDoc, getDocFromServer, getDocs, getDocsFromServer, getFirestore, limit, orderBy, query, runTransaction, serverTimestamp, terminate, Timestamp, updateDoc, where, type Firestore, type QueryConstraint } from 'firebase/firestore';
import { buildReport, compareReport, dayNumber, pendingPeriods, localDay, addDays, monday, tasksForPeriod, type Cadence, type Policy, type RecordRow, type Report } from '../src/assistant/engine.ts';

const stateDir = resolve(process.env.TRACKMASTER_STATE_DIR ?? './agent-state');
mkdirSync(stateDir, { recursive: true });
const publishing = process.argv[2] === 'benefits';
const routedPartialAi=['pilot-route-partial-check','pilot-route-partial-create'].includes(process.argv[2]);
const partialAi = routedPartialAi||['pilot-ai-partial-check', 'pilot-ai-partial-create'].includes(process.argv[2]);
const routedAi = routedPartialAi||['pilot-route-check','pilot-route-create'].includes(process.argv[2]);
const aiCheck = ['pilot-ai-check', 'pilot-ai-partial-check','pilot-route-check','pilot-route-partial-check'].includes(process.argv[2]);
const aiCreate = ['pilot-ai-create', 'pilot-ai-partial-create','pilot-route-create','pilot-route-partial-create'].includes(process.argv[2]);
const meterPreview=process.argv[2]==='meter-preview', meterPublish=process.argv[2]==='meter-sync';
const routePreview=process.argv[2]==='model-route-preview';
const memoryIndex=process.argv[2]==='memory-index';
const ttsReport=process.argv[2]==='report-tts-create';
const braveAdvice=process.argv[2]==='brave-advice';
const explicitCheck = routePreview || meterPreview || meterPublish || aiCheck || aiCreate || memoryIndex || ttsReport || ['report-tts-budget','health', 'validate-live', 'pilot-check', 'pilot-create', 'pilot-status', 'synthetic-budget', 'synthetic-compare', 'synthetic-retry-budget', 'synthetic-retry','specialist-preview','specialist-budget','specialist-validate','specialist-batch','specialist-enable','memory-preview','memory-enable','quota-expand','antigravity-preview','antigravity-budget','antigravity-validate','antigravity-enable','antigravity-disable'].includes(process.argv[2]);
const lock = resolve(stateDir, publishing ? 'benefits.lock' : 'process.lock');
function createLock(path: string) {
  try { writeFileSync(path, String(Date.now()), { flag: 'wx' }); return true; }
  catch { return false; }
}
function acquireLock() {
  if (createLock(lock)) return true;
  const prior = statSync(lock, { throwIfNoEntry: false });
  if (!prior) return createLock(lock);
  if (Date.now() - prior.mtimeMs < 15 * 60000) return false;

  // Only one process may reclaim a stale lock. A fresh lock always wins.
  const reclaim = lock + '.reclaim';
  if (!createLock(reclaim)) return false;
  try {
    const current = statSync(lock, { throwIfNoEntry: false });
    if (current && Date.now() - current.mtimeMs < 15 * 60000) return false;
    if (current) unlinkSync(lock);
    return createLock(lock);
  } finally { unlinkSync(reclaim); }
}
if (!acquireLock()) {
  console.log(braveAdvice ? JSON.stringify({ status: 'busy' }) : 'Otra revisión está en curso.');
  process.exit(publishing || explicitCheck ? 1 : 0);
}
let activeApp: FirebaseApp | undefined, activeDb: Firestore | undefined;
let stage = 'lectura de la configuración';
try {
  if (process.argv[2] === 'pilot-create' && (process.argv.length !== 5 || process.argv[4] !== '--confirm-create-only' || !/^\d{4}-\d{2}-\d{2}$/.test(process.argv[3]))) throw Error('PILOT_CONFIRMATION_REQUIRED');
  const configPath = resolve(process.env.TRACKMASTER_CONFIG ?? './agent/config.json');
  const config = JSON.parse(readFileSync(configPath, 'utf8'));
  const scheduled=process.argv[2]==='run-due'&&process.argv[3]==='--scheduled-from';
  const scheduledQueue=scheduled&&process.argv.length===5?scheduledPeriods(new Date(),process.argv[4]):undefined;
  if(process.argv[2]==='run-due'&&process.argv.length!==3&&!scheduledQueue)throw Error('INVALID_SCHEDULE_ARGUMENTS');
  if(scheduledQueue&&scheduledQueue.length===0){console.log(JSON.stringify({status:'no-period-due',modelCalls:0,firebaseWrites:0}));}
  async function memoryBudget() {
    const {quotaDay}=await import('./intelligence.ts');
    const {validatedSpecialists}=await import('./specialist-routing.ts');
    const {sanitizeMeter}=await import('./meter-sync.ts');
    const day=quotaDay(),policy=productionGeminiOptions(config),cap=policy.dailyLimit??0;
    const validated=validatedSpecialists(stateDir,day).some(m=>m==='gemini-embedding-2');
    const keyPresent=existsSync(resolve(stateDir,'memory-key.dpapi'));
    let used:number|null=null;
    try {const m=sanitizeMeter(JSON.parse(readFileSync(resolve(stateDir,'meter.json'),'utf8')),cap);if(m.day<=day)used=m.day===day?m.calls:0;}catch { /* fail closed */ }
    const remaining=used===null?0:Math.max(0,cap-used);
    return {day,cap,used,remaining,enabled:policy.memory===true,validated,keyPresent,ready:policy.memory===true&&validated&&keyPresent&&remaining>0,modelCalls:0,firebaseReads:0,firebaseWrites:0};
  }
  let indexBudget:Awaited<ReturnType<typeof memoryBudget>>|undefined;
  async function speechBudget() {
    const {quotaDay}=await import('./intelligence.ts'),{TTS_MODEL}=await import('./report-tts.ts');
    const {validatedSpecialists}=await import('./specialist-routing.ts'),{sanitizeMeter}=await import('./meter-sync.ts');
    const day=quotaDay(),cap=productionGeminiOptions(config).dailyLimit??0;
    let used:number|null=null,ttsCalls=0,limited=0;
    try{const m=sanitizeMeter(JSON.parse(readFileSync(resolve(stateDir,'meter.json'),'utf8')),cap);if(m.day<=day){used=m.day===day?m.calls:0;ttsCalls=m.day===day?m.models[TTS_MODEL]?.calls??0:0;limited=m.day===day?m.models[TTS_MODEL]?.limited??0:0;}}catch{/* fail closed */}
    const validated=validatedSpecialists(stateDir,day).includes(TTS_MODEL);
    const remaining=used===null?0:Math.max(0,cap-used);
    const reason=!validated?'synthetic-validation-required':used===null?'meter-invalid':!remaining?'budget-exhausted':ttsCalls>=5?'tts-local-limit':limited?'model-limited':'available';
    return {day,cap,used,remaining,ttsCalls,ttsCap:5,validated,ready:reason==='available',reason,modelCalls:0,firebaseReads:0,firebaseWrites:0};
  }
  if(meterPublish && (process.argv.length!==4||process.argv[3]!=='--confirm-meter-only')) throw Error('METER_CONFIRMATION_REQUIRED');
  function credentials() {
    if (process.platform === 'linux') {
      const dir=process.env.CREDENTIALS_DIRECTORY;
      if(!dir) throw Error('systemd credentials required');
      return JSON.parse(readFileSync(resolve(dir,'agent.json'),'utf8'));
    }
    const secretPath = resolve(config.secretFile);
    if (process.platform !== 'win32') throw new Error('Las credenciales protegidas requieren Windows.');
    const encoded = Buffer.from(secretPath, 'utf8').toString('base64');
    const script = `$ErrorActionPreference='Stop'; [Console]::OutputEncoding=[Text.UTF8Encoding]::new($false); Import-Module (Join-Path $PSHOME 'Modules\\Microsoft.PowerShell.Security\\Microsoft.PowerShell.Security.psd1'); $p=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('${encoded}')); $s=Get-Content -LiteralPath $p -Raw | ConvertTo-SecureString; $b=[Runtime.InteropServices.Marshal]::SecureStringToBSTR($s); try {[Runtime.InteropServices.Marshal]::PtrToStringBSTR($b)} finally {[Runtime.InteropServices.Marshal]::ZeroFreeBSTR($b)}`;
    try {
      return JSON.parse(execFileSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', script], {
        encoding: 'utf8', windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'], timeout: 15000
      }));
    } catch { throw Error('No se pudieron abrir las credenciales DPAPI con este usuario de Windows.'); }
  }
  if (braveAdvice) {
    stage = 'sugerencias de Brave';
    const { runBraveAdvice } = await import('./brave-advice.ts');
    const result = await runBraveAdvice(stateDir, config, readFileSync(0, 'utf8'), () => credentials().geminiKey);
    console.log(JSON.stringify(result));
  } else if(process.argv[2]==='report-tts-budget') {
    stage='report-tts-budget';const b=await speechBudget();console.log(JSON.stringify(b));process.exitCode=b.ready?0:2;
  } else if(['antigravity-preview','antigravity-budget','antigravity-validate','antigravity-enable','antigravity-disable'].includes(process.argv[2])) {
    stage='antigravity-audit';
    const {ANTIGRAVITY,AUDIT_CONTRACT,TOKEN_LIMIT,auditValidated}=await import('./antigravity.ts');
    const {quotaDay}=await import('./intelligence.ts');
    const {sanitizeMeter}=await import('./meter-sync.ts');
    const cmd=process.argv[2],day=quotaDay(),cap=productionGeminiOptions(config).dailyLimit??0;
    const file=resolve(stateDir,'antigravity-'+day+'.json');
    let used:number|null=null,agentCalls=0,limited=0;
    try{const m=sanitizeMeter(JSON.parse(readFileSync(resolve(stateDir,'meter.json'),'utf8')),cap);if(m.day<=day){used=m.day===day?m.calls:0;agentCalls=m.day===day?m.models[ANTIGRAVITY]?.calls??0:0;limited=m.day===day?m.models[ANTIGRAVITY]?.limited??0:0;}}catch{/* fail closed */}
    const remaining=used===null?0:Math.max(0,cap-used),validated=auditValidated(stateDir,day);
    const reason=validated?'already-validated':used===null?'meter-invalid-or-missing':existsSync(file)?'already-reserved-today':limited?'model-limited-today':agentCalls?'already-attempted-today':remaining<1?'budget-exhausted':'available';
    const ready=reason==='available';
    const base={model:ANTIGRAVITY,day,cap,used,remaining,ready,reason,validated,enabled:productionGeminiOptions(config).analyst===true,tokenLimit:TOKEN_LIMIT,maxInteractions:1,modelCalls:0,firebaseReads:0,firebaseWrites:0};
    if(['antigravity-preview','antigravity-budget'].includes(cmd)&&process.argv.length===3){console.log(JSON.stringify(base));if(cmd==='antigravity-budget'&&!ready)process.exitCode=2;}
    else if(cmd==='antigravity-validate'&&process.argv.length===4&&process.argv[3]==='--confirm-one-synthetic-free-tier'){
      if(!ready||used===null){console.log(JSON.stringify(base));process.exitCode=2;}else {
      const {plausibleGeminiKey}=await import('./gemini-diagnostics.ts');
      const key=credentials().geminiKey;
      if(!plausibleGeminiKey(key)||quotaDay()!==day)throw Error('ANTIGRAVITY_KEY_OR_DAY_INVALID');
      const initial={contract:AUDIT_CONTRACT,day,model:ANTIGRAVITY,syntheticOnly:true,status:'reserved',time:new Date().toISOString()};
      writeFileSync(file,JSON.stringify(initial),{flag:'wx',mode:0o600});
      const ai=intelligence(stateDir,'synthetic-antigravity',{dailyLimit:Math.min(cap,used+1),syntheticValidation:true,quotaDayGuard:day},key);
      const valid=await ai.probeAntigravity(),transport=ai.antigravityStatus(),modelCalls=ai.count();
      const counter=ai.meter().models[ANTIGRAVITY];
      const result={...initial,status:valid&&modelCalls===1?'validated':'failed',valid,modelCalls,transport:transport??null,providerStatus:counter?.last??'not-attempted',inputTokens:counter?.input??0,outputTokens:counter?.output??0,ms:counter?.ms??0,firebaseReads:0,firebaseWrites:0};
      writeFileSync(file+'.new',JSON.stringify(result),{flag:'wx',mode:0o600});renameSync(file+'.new',file);
      console.log(JSON.stringify(result));process.exitCode=result.status==='validated'?0:2;
      }
    } else if((cmd==='antigravity-enable'&&process.argv.length===4&&process.argv[3]==='--confirm-weekly-aggregate-free-tier')||(cmd==='antigravity-disable'&&process.argv.length===3)){
      if(cmd==='antigravity-enable'&&(!validated||config.allowGeminiReports!==true))throw Error('ANTIGRAVITY_REQUIRES_VALIDATION_AND_REPORT_CONSENT');
      config.allowAntigravityAudit=cmd==='antigravity-enable';
      const temp=configPath+'.antigravity.new';writeFileSync(temp,JSON.stringify(config,null,2)+'\n',{flag:'wx',mode:0o600});renameSync(temp,configPath);
      console.log(JSON.stringify({...base,enabled:config.allowAntigravityAudit,modelCalls:0}));
    } else throw Error('ANTIGRAVITY_CONFIRMATION_REQUIRED');
  } else if(process.argv[2]==='quota-expand') {
    stage='local-budget-config-only';
    if(process.argv.length!==4||process.argv[3]!=='--confirm-30-free-tier')throw Error('BUDGET_CONFIRMATION_REQUIRED');
    const old=productionGeminiOptions(config).dailyLimit??0;
    const {sanitizeMeter}=await import('./meter-sync.ts');const {quotaDay}=await import('./intelligence.ts');
    const m=sanitizeMeter(JSON.parse(readFileSync(resolve(stateDir,'meter.json'),'utf8')),old),day=quotaDay();
    if(m.day>day||old===0||old>30)throw Error('BUDGET_CONFIGURATION_CONFLICT');
    config.dailyLimit=30;const temp=configPath+'.quota.new';writeFileSync(temp,JSON.stringify(config,null,2)+'\n',{flag:'wx',mode:0o600});renameSync(temp,configPath);
    const used=m.day===day?m.calls:0;console.log(JSON.stringify({previousCap:old,cap:30,day,used,remaining:Math.max(0,30-used),modelCalls:0,firebaseReads:0,firebaseWrites:0}));
  } else if(process.argv[2]==='memory-preview'||process.argv[2]==='memory-enable') {
    stage='semantic-memory-configuration-only';
    if(process.argv[2]==='memory-enable') {
      if(process.argv.length!==4||process.argv[3]!=='--confirm-aggregate-memory-free-tier')throw Error('MEMORY_CONFIRMATION_REQUIRED');
      const previous=await memoryBudget();
      if(!previous.validated||config.allowGeminiReports!==true)throw Error('MEMORY_REQUIRES_VALIDATED_EMBEDDING_AND_REPORT_CONSENT');
      const {initializeMemoryKey}=await import('./semantic-memory.ts');
      initializeMemoryKey(stateDir);
      config.allowSemanticMemory=true;
      const temp=configPath+'.memory.new';writeFileSync(temp,JSON.stringify(config,null,2)+'\n',{flag:'wx',mode:0o600});renameSync(temp,configPath);
    } else if(process.argv.length!==3)throw Error('MEMORY_CONFIRMATION_REQUIRED');
    console.log(JSON.stringify(await memoryBudget()));
  } else if (routePreview) {
    stage='model-route-preview';
    if(process.argv.length!==3) throw Error('INVALID_PREVIEW_ARGUMENTS');
    const policy=productionGeminiOptions(config);
    const {readMeterSnapshot}=await import('./meter-sync.ts');
    let budget: {day:string;calls:number;remaining:number}|null=null;
    try {const m=readMeterSnapshot(stateDir,policy.dailyLimit);budget={day:m.day,calls:m.calls,remaining:Math.max(0,m.cap-m.calls)};} catch { /* no reset, no guessed balance */ }
    const {specialistRoutePreview}=await import('./specialist-routing.ts');
    const {quotaDay}=await import('./intelligence.ts');
    console.log(JSON.stringify({primary:policy.model,fallback:policy.fallbackModel,automaticGeminiAllowed:policy.networkEnabled,cap:policy.dailyLimit,maxAttemptsPerReport:2,coverage:'complete-final-only',budget,specialists:specialistRoutePreview(stateDir,quotaDay(),policy.specialistReports===true),modelCalls:0,firebaseReads:0,firebaseWrites:0}));
  } else if(process.argv[2]==='specialist-batch') {
    stage='specialist-batch-synthetic-only';
    if(process.argv.length!==4||!['--confirm-synthetic-free-tier','--confirm-synthetic-retry-free-tier'].includes(process.argv[3]))throw Error('SPECIALIST_CONFIRMATION_REQUIRED');
    const retry=process.argv[3]==='--confirm-synthetic-retry-free-tier';
    const {specialistBudget,validateSpecialist}=await import('./specialist-validation.ts');
    const {validatedSpecialists}=await import('./specialist-routing.ts');
    const {quotaDay}=await import('./intelligence.ts');
    const day=quotaDay(),validated=validatedSpecialists(stateDir,day);
    const queue=['gemma-4-26b-a4b-it','gemini-3.8-flash','gemini-4-hydrogen','gemini-helium','gemma-4-31b-it','gemini-embedding-2','gemini-decision-1','gemini-3.6-flash'];
    const results:unknown[]=[];let modelCalls=0;let key:string|undefined;
    for(const model of queue) {
      if(validated.some(v=>v===model))continue;
      if(quotaDay()!==day)break;
      const budget=specialistBudget(stateDir,config,model,new Date(),retry);
      if(budget.remaining<1)break;
      if(!budget.ready){results.push({model,status:'skipped',reason:budget.reason});continue;}
      key??=credentials().geminiKey;
      const result=await validateSpecialist(stateDir,config,model,key,retry);
      results.push(result);modelCalls+=result.modelCalls;
      const status='providerStatus' in result?result.providerStatus:'preflight' in result?result.preflight:'';
      if(typeof status==='string'&&(/^HTTP (401|403|429)\b/.test(status)||status.startsWith('network:')))break;
    }
    const confirmed=validatedSpecialists(stateDir,day),pending=queue.filter(model=>!confirmed.some(v=>v===model));
    console.log(JSON.stringify({status:pending.length?'pending-or-blocked':'complete',syntheticOnly:true,day,modelCalls,firebaseReads:0,firebaseWrites:0,results,validated:confirmed,pending}));
  } else if(process.argv[2]==='specialist-enable') {
    stage='specialist-enable-config-only';
    if(process.argv.length!==4||process.argv[3]!=='--confirm-aggregate-reports-free-tier')throw Error('SPECIALIST_CONFIRMATION_REQUIRED');
    const {specialistRoutePreview,ROUTE_MODELS,validatedSpecialists}=await import('./specialist-routing.ts');
    const {quotaDay}=await import('./intelligence.ts');
    const day=quotaDay(),validated=validatedSpecialists(stateDir,day);
    if(!validated.some(m=>ROUTE_MODELS.some(r=>r===m)))throw Error('NO_VALIDATED_REPORT_SPECIALIST');
    config.allowGeminiReports=true;config.allowSpecialistReports=true;
    const temp=configPath+'.specialists.new';
    writeFileSync(temp,JSON.stringify(config,null,2)+'\n',{flag:'wx',mode:0o600});
    renameSync(temp,configPath);
    console.log(JSON.stringify({configured:true,cap:productionGeminiOptions(config).dailyLimit,...specialistRoutePreview(stateDir,day,true),modelCalls:0,firebaseReads:0,firebaseWrites:0}));
  } else if(['specialist-preview','specialist-budget','specialist-validate'].includes(process.argv[2])) {
    stage='specialist-validation';
    const { specialistPreview,specialistBudget,validateSpecialist }=await import('./specialist-validation.ts');
    const cmd=process.argv[2],model=process.argv[3];
    if(cmd==='specialist-preview'&&process.argv.length===3)console.log(JSON.stringify(specialistPreview(stateDir,config)));
    else if(cmd==='specialist-budget'&&process.argv.length===4){const b=specialistBudget(stateDir,config,model);console.log(JSON.stringify({...b,model,modelCalls:0,firebaseReads:0,firebaseWrites:0}));process.exitCode=b.ready?0:2;}
    else if(cmd==='specialist-validate'&&process.argv.length===5&&process.argv[4]==='--confirm-one-synthetic-free-tier'){
      const b=specialistBudget(stateDir,config,model);
      if(!b.ready){console.log(JSON.stringify({...b,model,modelCalls:0,firebaseReads:0,firebaseWrites:0}));process.exitCode=2;}
      else {const result=await validateSpecialist(stateDir,config,model,credentials().geminiKey);console.log(JSON.stringify(result));process.exitCode=result.status==='validated'?0:2;}
    }else throw Error('SPECIALIST_CONFIRMATION_REQUIRED');
  } else if (meterPreview) {
    stage='meter-preview';
    if(process.argv.length!==3) throw Error('METER_CONFIRMATION_REQUIRED');
    const {readMeterSnapshot}=await import('./meter-sync.ts');
    const m=readMeterSnapshot(stateDir,config.dailyLimit);
    console.log(JSON.stringify({day:m.day,cap:m.cap,calls:m.calls,remaining:Math.max(0,m.cap-m.calls),models:Object.keys(m.models),modelCalls:0,firebaseReads:0,firebaseWrites:0}));
  } else if (['synthetic-budget', 'synthetic-compare', 'synthetic-retry-budget', 'synthetic-retry'].includes(process.argv[2])) {
    stage = 'synthetic-comparison-budget';
    const { comparisonBudget, compareDailySynthetic, dailyRetryBudget, retryDailyFallback, DAILY_MODELS } = await import('./daily-comparison.ts');
    const retry = ['synthetic-retry-budget', 'synthetic-retry'].includes(process.argv[2]);
    const budget = retry ? dailyRetryBudget(stateDir, config) : comparisonBudget(stateDir, config);
    if (['synthetic-budget', 'synthetic-retry-budget'].includes(process.argv[2]) || !budget.ready) {
      // The receipt hash is an internal reservation key, not a diagnostic.
      const { day, cap, used, remaining, ready, reason, maxGenerations } = budget;
      console.log(JSON.stringify({ day, cap, used, remaining, ready, reason, maxGenerations, models: retry ? [DAILY_MODELS[1]] : DAILY_MODELS, modelCalls: 0, firebaseReads: 0, firebaseWrites: 0 }));
      process.exitCode = budget.ready ? 0 : 2;
    } else {
      if (process.argv.length !== 4 || process.argv[3] !== (retry ? '--confirm-free-tier-one' : '--confirm-free-tier-two')) throw Error('SYNTHETIC_COMPARISON_CONFIRMATION_REQUIRED');
      stage = 'synthetic-comparison-credentials';
      const secrets = credentials();
      stage = 'synthetic-comparison-models-only';
      const result = await (retry ? retryDailyFallback(stateDir, config, secrets.geminiKey) : compareDailySynthetic(stateDir, config, secrets.geminiKey));
      const models = result.models.map(({ model, attempted, valid, status, ms, inputTokens, outputTokens }) => ({ model, attempted, valid, status, ms, inputTokens, outputTokens }));
      console.log(JSON.stringify({ status: result.status, syntheticOnly: true, modelCalls: result.modelCalls, firebaseReads: 0, firebaseWrites: 0, preflight: 'preflight' in result ? result.preflight : undefined, models }));
      process.exitCode = ['both-valid', 'both-valid-after-retry'].includes(result.status) ? 0 : 2;
    }
  } else if(scheduledQueue&&scheduledQueue.length===0) {
    // No network access until a period is due.
  } else {
  let indexKey:Buffer|undefined;
  let ttsBudget:Awaited<ReturnType<typeof speechBudget>>|undefined;
  if(ttsReport){
    stage='report-tts-gate';
    if(process.argv.length!==5||process.argv[4]!=='--confirm-speak-aggregate-free-tier'||!/^(daily|weekly|monthly)-\d{4}-\d{2}-\d{2}$/.test(process.argv[3]))throw Error('TTS_CONFIRMATION_REQUIRED');
    ttsBudget=await speechBudget();if(!ttsBudget.ready||ttsBudget.used===null){console.log(JSON.stringify(ttsBudget));throw Error('TTS_BUDGET_NOT_READY');}
  }
  if(memoryIndex) {
    stage='semantic-memory-budget';
    if(process.argv.length!==4||process.argv[3]!=='--confirm-index-aggregate-free-tier')throw Error('MEMORY_CONFIRMATION_REQUIRED');
    indexBudget=await memoryBudget();if(!indexBudget.ready){console.log(JSON.stringify(indexBudget));throw Error('MEMORY_BUDGET_NOT_READY');}
    const {loadMemoryKey}=await import('./semantic-memory.ts');indexKey=loadMemoryKey(stateDir);
  }
  if (aiCheck || aiCreate) {
    stage = 'pilot-ai-budget';
    if (process.argv.length !== (aiCreate ? 5 : 4) || (aiCreate && process.argv[4] !== (routedPartialAi?'--confirm-dec25-routed-partial-free-tier':routedAi?'--confirm-routed-free-tier-aggregate':partialAi ? '--confirm-partial-aggregate-to-google' : '--confirm-aggregate-to-google')) || (partialAi && process.argv[3] !== (routedPartialAi?'2026-12-25':'2026-12-24'))) throw Error('PILOT_CONFIRMATION_REQUIRED');
    if(routedAi && process.argv[3]!==addDays(localDay(new Date()),-1)) throw Error('PILOT_DAY_NOT_AVAILABLE');
    const { aiPilotBudget, routedPilotBudget } = await import('./pilot-ai.ts');
    const budget = (routedAi?routedPilotBudget:aiPilotBudget)(stateDir, config, process.argv[3]);
    if (!budget.ready) { console.log(JSON.stringify({ ...budget, modelCalls: 0, published: false })); throw Error('PILOT_AI_NOT_READY'); }
  }
  stage = 'descifrado local de credenciales';
  const secrets=credentials();
  stage = 'autenticación en Firebase';
  const app = initializeApp(config.firebase);
  activeApp = app;
  const auth = getAuth(app);
  const identity = await signInWithEmailAndPassword(auth, secrets.email, secrets.password);
  stage = 'verificación de identidad del agente';
  if (identity.user.uid !== config.agentUid || identity.user.uid === config.ownerUid) throw new Error('Identidad de agente incorrecta.');
  const db = getFirestore(app);
  activeDb = db;
  stage = 'lectura de users/{ownerUid}/meta/sync';
  const metaRef = doc(db, 'users', config.ownerUid, 'meta', 'sync');
  const meta = await (scheduled || memoryIndex || ttsReport || meterPublish || aiCheck || aiCreate || ['pilot-check', 'pilot-create', 'pilot-status'].includes(process.argv[2]) ? getDocFromServer(metaRef) : getDoc(metaRef));
  if (!meta.exists()) throw new Error('Android todavía no ha publicado un dataset.');
  const dataset = meta.data().datasetId;
  const base = `users/${config.ownerUid}/datasets/${dataset}`;
  if(ttsReport) {
    stage='report-tts-read-only';
    if(typeof dataset!=='string'||!dataset.trim()||dataset.includes('/')||dataset==='.'||dataset==='..'||!ttsBudget||ttsBudget.used===null)throw Error('TTS_DATASET_INVALID');
    const {reportSpeech,TTS_MODEL,readSpeechWav}=await import('./report-tts.ts');
    const {quotaDay}=await import('./intelligence.ts');
    const {plausibleGeminiKey}=await import('./gemini-diagnostics.ts');
    const id=process.argv[3],start=id.slice(id.indexOf('-')+1);
    if(!Number.isFinite(Date.parse(start+'T00:00Z'))||addDays(start,0)!==start)throw Error('TTS_REPORT_ID_INVALID');
    const snapshot=await getDocFromServer(doc(db,base,'reports',id));
    const r=snapshot.data() as Report|undefined;
    if(!snapshot.exists()||!r||r.id!==id||r.periodStart!==start||id!==r.cadence+'-'+r.periodStart)throw Error('TTS_REPORT_NOT_FOUND');
    const spoken=reportSpeech(r);
    const folder=resolve(stateDir,'report-audio');mkdirSync(folder,{recursive:true});
    const hash=createHash('sha256').update(base+'|'+id+'|'+spoken+'|'+TTS_MODEL).digest('hex').slice(0,24);
    const wav=resolve(folder,id+'-'+hash+'.wav'),receipt=wav+'-'+ttsBudget.day+'.json';
    if(existsSync(wav)){readSpeechWav({status:'completed',steps:[{type:'model_output',content:[{type:'audio',mime_type:'audio/wav',data:readFileSync(wav).toString('base64')}]}]});console.log(JSON.stringify({ready:true,reused:true,path:wav,modelCalls:0,firebaseWrites:0}));}
    else if(existsSync(receipt)){console.log(JSON.stringify({ready:false,reason:'audio-already-reserved',modelCalls:0,firebaseWrites:0}));process.exitCode=2;}
    else {
      if(quotaDay()!==ttsBudget.day||!plausibleGeminiKey(secrets.geminiKey))throw Error('TTS_KEY_OR_DAY_INVALID');
      writeFileSync(receipt,JSON.stringify({status:'reserved',day:ttsBudget.day,model:TTS_MODEL}),{flag:'wx',mode:0o600});
      stage='report-tts-generation';
      const ai=intelligence(stateDir,base,{dailyLimit:Math.min(ttsBudget.cap,ttsBudget.used+1),quotaDayGuard:ttsBudget.day,manualTts:true,networkEnabled:true},secrets.geminiKey);
      const audio=await ai.speakReport(r);
      if(audio&&ai.count()===1)writeFileSync(wav,audio,{flag:'wx',mode:0o600});
      const result={ready:!!audio&&ai.count()===1,model:TTS_MODEL,modelCalls:ai.count(),firebaseWrites:0,status:audio?'generated':ai.meter().models[TTS_MODEL]?.last??'blocked'};
      writeFileSync(receipt+'.new',JSON.stringify(result),{flag:'wx',mode:0o600});renameSync(receipt+'.new',receipt);
      console.log(JSON.stringify({...result,...(result.ready?{path:wav}:{})}));process.exitCode=result.ready?0:2;
    }
  } else if(memoryIndex) {
    stage='semantic-memory-index-read-only';
    if(typeof dataset!=='string'||!dataset.trim()||dataset.includes('/')||dataset==='.'||dataset==='..'||!indexBudget||indexBudget.used===null)throw Error('MEMORY_DATASET_INVALID');
    const batch=await getDocsFromServer(query(collection(db,base,'reports'),orderBy('periodStart','desc'),limit(30)));
    const ai=intelligence(stateDir,base,{...productionGeminiOptions(config),dailyLimit:Math.min(indexBudget.cap,indexBudget.used+5),quotaDayGuard:indexBudget.day},secrets.geminiKey,indexKey);
    const stats:Record<string,number>={};
    for(const row of [...batch.docs].reverse()) {
      const report=row.data() as Report;
      if(report.id!==row.id)continue;
      const result=await ai.indexMemory(report);stats[result.status]=(stats[result.status]??0)+1;
      if(ai.count()>=5||['unavailable','protected-index-unavailable','disabled'].includes(result.status))break;
    }
    console.log(JSON.stringify({status:'index-pass-complete',reportsRead:batch.size,stats,index:ai.memoryStatus(),modelCalls:ai.count(),firebaseWrites:0,published:false}));
    indexKey?.fill(0);
  } else if (meterPublish) {
    stage='meter-only-sync';
    const {readMeterSnapshot,syncMeter}=await import('./meter-sync.ts');
    const snapshot=readMeterSnapshot(stateDir,config.dailyLimit);
    const result=await syncMeter(db,config.ownerUid,dataset,snapshot);
    console.log(JSON.stringify(result));
  } else if (process.argv[2] === 'pilot-check') {
    stage = 'read-only personal report availability';
    const stamp = meta.data().lastCompletedAt;
    const result = await checkPilot(dataset, stamp instanceof Timestamp ? stamp.toMillis() : null, new Date(), async day =>
      (await getDocFromServer(doc(db, base, 'reports', `daily-${day}`))).exists());
    console.log(JSON.stringify(result));
    process.exitCode = result.fresh && result.candidate ? 0 : 2;
  } else if (process.argv[2] === 'pilot-status') {
    stage = 'pilot-status-only';
    const day = process.argv[3];
    if (!/^\d{4}-\d{2}-\d{2}$/.test(day) || !Number.isFinite(Date.parse(day + 'T00:00Z')) || addDays(day, 0) !== day || typeof dataset !== 'string' || !dataset.trim() || dataset.includes('/') || dataset === '.' || dataset === '..') throw Error('Invalid pilot status parameters');
    const current = await getDocFromServer(doc(db, base, 'reports', `daily-${day}`));
    const exists = current.exists();
    const value = current.data();
    const localTemplate = exists && value?.narrativeSource === 'template' && value?.id === `daily-${day}` && value.periodStart === day && value.periodEnd === day && value.cadence === 'daily' && value.phase === 'final' && Array.isArray(value.proposalIds) && value.proposalIds.length === 0;
    console.log(JSON.stringify({ connected: true, date: day, exists, localTemplate, modelCalls: 0, wrote: false }));
    process.exitCode = exists ? 3 : 0;
  } else if (aiCheck) {
    stage = 'pilot-ai-availability-read-only';
    const day = process.argv[3];
    const stamp = meta.data().lastCompletedAt;
    const completeThrough = assertPilotDay(dataset, stamp instanceof Timestamp ? stamp.toMillis() : null, new Date(), day);
    const exists = (await getDocFromServer(doc(db, base, 'reports', `daily-${day}`))).exists();
    if (exists) {
      console.log(JSON.stringify({ connected: true, fresh: true, completeThrough, date: day, exists, modelCalls: 0, published: false }));
      process.exitCode = 3;
    } else {
      const { firestorePilotStore, sourceMetadata, diagnosePilotCoverage } = await import('./pilot-create.ts');
      const source = sourceMetadata(meta);
      const coverage = await diagnosePilotCoverage(firestorePilotStore(db, config.ownerUid, source, name => { stage = name; }), source, day);
      console.log(JSON.stringify({ connected: true, fresh: true, completeThrough, exists: false, ...coverage }));
      const expectedUnknown=routedPartialAi?3:1;
      const eligible = partialAi ? coverage.coverage === 'partial' && coverage.unknownHabitCount === expectedUnknown && coverage.unknownHabitOccurrences === expectedUnknown && coverage.unknownTaskCount === 0 : coverage.coverage === 'complete';
      process.exitCode = eligible && coverage.phase === 'final' ? 0 : 4;
    }
  } else if (aiCreate) {
    stage = 'pilot-ai-create-only';
    const { firestorePilotStore, sourceMetadata, runAiPilot } = await import('./pilot-create.ts');
      const { reviewPrimaryPilot, reviewRoutedPilot } = await import('./pilot-ai.ts');
    const source = sourceMetadata(meta);
    const day = process.argv[3];
    const result = await runAiPilot(firestorePilotStore(db, config.ownerUid, source, name => { stage = name; }), source, day, report => {
      stage = 'pilot-ai-aggregate-generation';
        return routedAi?reviewRoutedPilot(stateDir,config,secrets.geminiKey,day,report,partialAi):reviewPrimaryPilot(stateDir, config, secrets.geminiKey, day, report, partialAi);
      }, new Date(), partialAi,routedAi);
    console.log(JSON.stringify(result));
  } else if (process.argv[2] === 'pilot-create') {
    stage = 'create-only daily report and server verification';
    const { firestorePilotStore, sourceMetadata, runPilot } = await import('./pilot-create.ts');
    const source = sourceMetadata(meta);
    const result = await runPilot(firestorePilotStore(db, config.ownerUid, source, name => { stage = name; }), source, process.argv[3]);
    console.log(JSON.stringify(result));
  } else {
  const syncAge = Date.now() - (meta.data().lastCompletedAt?.toMillis() ?? 0);
  const fresh = syncAge >= 0 && syncAge < 86400000;
  const completeThrough = addDays(localDay(new Date(meta.data().lastCompletedAt?.toMillis() ?? 0)), -1);
  if (process.argv[2] === 'health') { console.log(JSON.stringify({ connected: true, fresh, completeThrough, dataset, localDay: localDay() })); process.exitCode = fresh ? 0 : 2; }
  else if (process.argv[2] === 'validate-live') {
    stage = 'verificación de catálogo (solo lectura)';
    const local = JSON.parse(readFileSync(resolve('src/beneficios.json'), 'utf8'));
    const published = await getDoc(doc(db, base, 'reports', 'student-benefits'));
    const remote = published.exists() ? JSON.parse(published.data().payload) : null;
    const catalog = { exists: published.exists(), matches: remote !== null && JSON.stringify(remote) === JSON.stringify(local), date: remote?.date ?? null };
    console.log('Firebase:', JSON.stringify({ connected: true, fresh, catalog }));
    stage = 'validación de modelos con datos ficticios';
    const { validateLive } = await import('./validate-live.ts');
    const result = await validateLive(stateDir, config, secrets.geminiKey, { connected: true, fresh, catalog }, process.argv.includes('--retry-five'));
    if (!catalog.matches || !result.models.some(m => m.valid)) process.exitCode = 2;
  } else if (process.argv[2] === 'benefits') {
    stage = 'validación del catálogo local';
    const payload = readFileSync(resolve('src/beneficios.json'), 'utf8');
    const { date } = JSON.parse(payload);
    const id = 'student-benefits';
    const ref = doc(db, base, 'reports', id);
    stage = 'publicación del informe privado';
    await runTransaction(db, async tx => {
      const prior = await tx.get(ref);
      if (prior.data()?.date > date) throw Error('Existe un informe posterior');
      if (prior.data()?.payload !== payload) tx.set(ref, {
        id, date, payload, proposalIds: [], rulesVersion: 'fixed-step-v1',
        summary: 'Beneficios estudiantiles · ' + date, generatedAt: serverTimestamp()
      });
    });
    stage = 'verificación del informe publicado';
    if ((await getDoc(ref)).data()?.payload !== payload) throw Error('Entrega incompleta');
    console.log('Entrega verificada en Firebase', date);
  } else if(scheduled&&!scheduledQueue?.some(p=>fresh&&p.cutoff<=completeThrough&&(p.provisional||p.end<=completeThrough))) {
    console.log(JSON.stringify({status:'waiting-for-complete-sync',modelCalls:0,firebaseWrites:0}));
  } else {
    stage = 'generación de informes personales';
    let periods = scheduledQueue??pendingPeriods(new Date());
    if(scheduled) {
      periods=periods.filter(p=>fresh&&p.cutoff<=completeThrough&&(p.provisional||p.end<=completeThrough));
    }
    if (process.argv[2] === 'generate') {
      const cadence = process.argv[process.argv.indexOf('--cadence') + 1] as Cadence;
      const start = process.argv[process.argv.indexOf('--period') + 1];
      if (!['daily', 'weekly', 'monthly'].includes(cadence) || !/^\d{4}-\d{2}-\d{2}$/.test(start) || !Number.isFinite(Date.parse(start + 'T00:00Z')) || start > localDay()) throw new Error('Período inválido.');
      const end = cadence === 'daily' ? start : cadence === 'weekly' ? addDays(start, 6) : addDays(new Date(Date.UTC(Number(start.slice(0, 4)), Number(start.slice(5, 7)), 1)).toISOString().slice(0, 10), -1);
      if (cadence === 'weekly' && monday(start) !== start) throw new Error('La semana debe empezar en lunes.');
      const closedDay = addDays(localDay(), -1);
      if (start > closedDay) throw new Error('El período todavía no tiene días cerrados.');
      const intendedCutoff = cadence === 'weekly' ? addDays(start, 5) : end;
      periods = [{ cadence, start, end, cutoff: intendedCutoff > closedDay ? closedDay : intendedCutoff, provisional: end > closedDay,
        propose: cadence === 'weekly' && (pendingPeriods(new Date()).find(p => p.cadence === 'weekly' && p.start === start)?.propose ?? false) }];
    } else if (process.argv[2] !== 'run-due') throw new Error('Usa run-due, generate o health.');
    const policy=productionGeminiOptions(config);
    let memoryKey:Buffer|undefined;
    if(policy.memory)try {const {loadMemoryKey}=await import('./semantic-memory.ts');memoryKey=loadMemoryKey(stateDir);}catch{console.log('Memoria semantica no disponible: clave protegida inaccesible. Se conservan los informes normales.');}
    const ai=intelligence(stateDir,base,policy,secrets.geminiKey,memoryKey);
    const lease = doc(db, base, 'agentState', 'current');
    const leased = await runTransaction(db, async tx => { const s = await tx.get(lease); if ((s.data()?.leaseUntil ?? 0) > Date.now()) return false; tx.set(lease, { leaseUntil: Date.now() + 15 * 60000, lastStartedAt: serverTimestamp(), status: 'running' }, { merge: true }); return true; });
    if (!leased) throw new Error('Otra ejecución conserva el bloqueo del dataset.');
    try {
      let reads=0;
      const fetchRows = async (kind: string, start?: string, end?: string, maximum?: number): Promise<RecordRow[]> => {
        if (reads >= 1800) throw new Error('Límite local de lecturas alcanzado; recuperar en la próxima ejecución.');
        const constraints: QueryConstraint[] = start ? [where('eventDay', '>=', dayNumber(start)), where('eventDay', '<=', dayNumber(end!)), orderBy('eventDay')] : [];
        const cap = Math.min(maximum ?? (start ? 1200 : 200), 1800 - reads);
        const s = await getDocs(query(collection(db, base, kind), ...constraints, limit(cap + 1)));
        reads += s.size;
        if (s.size > cap) throw new Error('El período supera el límite de lectura; no se genera un informe truncado.');
        return s.docs.map(d => ({ ...d.data(), id: d.id, data: { ...d.data().data, recordKey: d.data().recordKey } } as RecordRow));
      };
      const habits = await fetchRows('habits'), accounts = await fetchRows('accounts');
      const allTasks = await fetchRows('tasks', undefined, undefined, 1200);
      const policiesSnapshot = await getDocs(query(collection(db, base, 'habitPolicies'), limit(200)));
      const policies = Object.fromEntries(policiesSnapshot.docs.map(d => [d.id, d.data() as Policy]));
      for (const period of periods) {
        if (reads > 1650) break;
        const ref = doc(db, base, 'reports', `${period.cadence}-${period.start}`);
        const existing = await getDoc(ref); reads++;
        // Manual create-only pilots have no inputHash. Preserve them during
        // unattended catch-up, even after Android sends a newer sync.
        if (existing.exists() && existing.data().phase === 'final' && !existing.data().inputHash && process.argv[2] === 'run-due') continue;
        if(scheduled&&existing.exists()&&existing.data().phase==='final'&&existing.data().coverage==='complete')continue;
        if (existing.exists() && existing.data().phase === 'final' && existing.data().sourceCompletedAt === meta.data().lastCompletedAt?.toMillis() && process.argv[2] !== 'generate') continue;
        const priorMonth = new Date(period.start + 'T12:00Z'); priorMonth.setUTCDate(1); priorMonth.setUTCMonth(priorMonth.getUTCMonth() - 1);
        const priorStart = period.cadence === 'monthly' ? priorMonth.toISOString().slice(0, 10) : addDays(period.start, period.cadence === 'weekly' ? -7 : -1);
        const prior = await getDoc(doc(db, base, 'reports', `${period.cadence}-${priorStart}`)); reads++;
        const logs = await fetchRows('habit_logs', period.start, period.end);
        const tasks = tasksForPeriod(allTasks, period.start, period.end);
        const sessions = await fetchRows('focus_sessions', period.start, period.end);
        const transactions = await fetchRows('transactions', period.start, period.end);
        const journal = await fetchRows('journal_metrics', period.start, period.end);
        const built = buildReport({ ...period, fresh, completeThrough, habits, accounts, tasks, logs, sessions, transactions, journal, policies, previous: prior?.data()?.evidence });
        if (period.cadence === 'weekly' && !period.provisional) {
          const final = buildReport({ ...period, cutoff: period.end, fresh, completeThrough, habits, accounts, tasks, logs, sessions, transactions, journal, policies, propose: false });
          built.report.evidence = final.report.evidence;
          built.report.metrics = final.report.metrics;
          built.report.summary = final.report.summary;
          built.report.coverage = final.report.coverage;
        }
        if (prior.exists()) compareReport(built.report, prior.data() as Report);
        if(scheduled&&existing.exists()&&existing.data().phase==='final'&&built.report.coverage!=='complete')continue;
        // The decision evidence frozen on Sunday survives Monday's finalization.
        if (existing.exists()) { built.report.proposalIds = existing.data().proposalIds; built.proposals = []; }
        const inputHash = createHash('sha256').update(JSON.stringify({ metrics: built.report.metrics, evidence: built.report.evidence, coverage: built.report.coverage, phase: built.report.phase, comparison: built.report.comparison })).digest('hex');
        if (existing.data()?.inputHash === inputHash && process.argv[2] !== 'generate') {
          await updateDoc(ref, { sourceCompletedAt: meta.data().lastCompletedAt?.toMillis() ?? 0 });
          continue;
        }
        const analysis=await ai.review(built.report);
        const written=await runTransaction(db, async tx => {
          const current = await tx.get(ref);
          if(scheduled&&current.exists()&&current.data().phase==='final'&&(!current.data().inputHash||current.data().coverage==='complete'))return false;
          // Concurrent approval must not be lost when the Sunday report is finalized.
          if (current.exists()) built.report.proposalIds = current.data().proposalIds;
          tx.set(ref, { ...built.report, analysis, inputHash, sourceCompletedAt: meta.data().lastCompletedAt?.toMillis() ?? 0, generatedAt: serverTimestamp() });
          if (!current.exists()) for (const p of built.proposals) tx.set(doc(db, base, 'proposals', p.id), { ...p, expiresAt: Timestamp.fromDate(new Date(p.expiresOn + 'T00:00:00-05:00')) });
          return true;
        });
        if(written)console.log(`Revisión guardada: ${built.report.id} (${built.report.narrativeSource}).`);
      }
      await runTransaction(db, async tx => { tx.set(lease, { leaseUntil: 0, lastCompletedAt: serverTimestamp(), status: 'ok', reads, modelCalls: ai.count(), meter:ai.meter() }, { mergeFields:['leaseUntil','lastCompletedAt','status','reads','modelCalls','meter'] }); });
    } catch (e) { await runTransaction(db, async tx => { tx.set(lease, { leaseUntil: 0, status: 'error', meter:ai.meter(), lastFailedAt: serverTimestamp() }, { mergeFields:['leaseUntil','status','meter','lastFailedAt'] }); }); throw e; }
  }
  }
  }
} catch (error) {
  const code = (error as { code?: unknown })?.code;
  const safeCode = typeof code === 'string' && /^[a-zA-Z0-9_/-]{1,80}$/.test(code) ? code : 'sin código';
  const message = error instanceof Error ? error.message : '';
  if((meterPublish||meterPreview)&&/^METER_(INVALID|NOT_CURRENT|REMOTE_CONFLICT|BUSY|DATASET_CHANGED|VERIFY_FAILED|CONFIRMATION_REQUIRED)$/.test(message)) console.error(message);
  if ((aiCheck || aiCreate || process.argv[2] === 'pilot-create') && /^PILOT_(CONFIRMATION_REQUIRED|DAY_NOT_AVAILABLE|ALREADY_EXISTS|NOT_LOCAL|SYNC_CHANGED|BUSY|READ_LIMIT|VERIFY_FAILED|AI_PARTIAL|AI_REVALIDATION_REQUIRED|AI_CALL_COUNT|AI_UNEXPECTED_RESULT|AI_NOT_READY|AI_INVALID_KEY)$/.test(message)) console.error(message);
  const known = ['Identidad de agente incorrecta.', 'Android todavía no ha publicado un dataset.', 'Existe un informe posterior', 'Entrega incompleta', 'No se pudieron abrir las credenciales DPAPI con este usuario de Windows.'];
  console.error('Etapa del fallo: ' + stage + ' (' + safeCode + ').');
  if (known.includes(message)) console.error(message);
  console.error('El asistente no terminó. No se cambiaron metas automáticamente.');
  process.exitCode = 1;
}
finally { if (activeDb) await terminate(activeDb); if (activeApp) await deleteApp(activeApp); if (existsSync(lock)) unlinkSync(lock); }
