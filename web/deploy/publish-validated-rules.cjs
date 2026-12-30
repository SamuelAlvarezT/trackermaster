// Run in the owner's local Windows session; never in GitHub Actions.
// Only the exact, emulator-tested Firestore candidate may be released.
const { readFileSync, mkdirSync, writeFileSync, existsSync } = require('node:fs');
const { resolve, join } = require('node:path');
const { createHash } = require('node:crypto');
const { execFileSync } = require('node:child_process');
const assert = require('node:assert/strict');

const root = resolve(__dirname, '../..');
const project = 'trackmaster-a3212';
const baselineBlob = 'ef95f5a301f551b2535c74bda36eeadab9e4a7a9';
const baselineSHA = '9025157dece43bb56e4c9cec29770f88217a085d7b349e87644c300484894f6e';
const candidateSHA = '288793d6e7859184c291eafb3af8bdb2a9499df12f72351fbd15e64a7f2a0ea7';
const sha = value => createHash('sha256').update(value).digest('hex');
const normalized = value => value.replace(/\r\n/g, '\n').trimEnd();
const matches = (a, b) => normalized(a) === normalized(b);
let phase = 'local-verification';

function verifiedLocalFiles() {
  const baseline = execFileSync('git', ['cat-file', 'blob', baselineBlob], {cwd:root});
  const candidate = readFileSync(join(root, 'firestore.rules'));
  if (sha(baseline) !== baselineSHA || sha(candidate) !== candidateSHA) {
    throw Error('LOCAL_RULES_HASH_MISMATCH');
  }
  return {baseline:baseline.toString('utf8'), candidate:candidate.toString('utf8')};
}

function classify(remote, local) {
  if (matches(remote, local.candidate)) return 'already-published';
  return matches(remote, local.baseline) ? 'approved-baseline' : 'unexpected-difference';
}

async function main() {
  const local = verifiedLocalFiles();
  if (process.argv[2] === '--self-test') {
    assert.equal(classify(local.baseline, local), 'approved-baseline');
    assert.equal(classify(local.candidate, local), 'already-published');
    assert.equal(classify(local.baseline.replace(/\n/g, '\r\n'), local), 'approved-baseline');
    assert.equal(classify(local.baseline + '\n// different content', local), 'unexpected-difference');
    assert.equal(classify('', local), 'unexpected-difference');
    console.log('5 comprobaciones locales aprobadas. Huellas correctas. Sin acceso a Firebase.');
    return;
  }
  const diagnose = process.argv[2] === '--diagnose';
  if (!diagnose && process.argv[2] !== '--publish') throw Error('NO_PUBLISH_CONFIRMATION');
  console.log('Proyecto: trackmaster-a3212 | Firestore (default) | solo reglas.');
  // Do not accept injected OAuth tokens or alternative endpoint/credential settings.
  delete process.env.FIREBASE_TOKEN;
  phase = 'load-cli';
  const sdk = require('node:module').createRequire(join(root,'web','package.json'));
  const origins = sdk('firebase-tools/lib/api');
  if (sdk('firebase-tools/package.json').version !== '15.32.1' ||
      origins.rulesOrigin() !== 'https://firebaserules.googleapis.com' ||
      origins.googleOrigin() !== 'https://www.googleapis.com' ||
      origins.authOrigin() !== 'https://accounts.google.com') throw Error('UNEXPECTED_FIREBASE_CLI');
  const auth = sdk('firebase-tools/lib/auth');
  const { requireAuth } = sdk('firebase-tools/lib/requireAuth');
  const rules = sdk('firebase-tools/lib/gcp/rules');
  phase = 'find-login';
  const account = auth.getProjectDefaultAccount(root);
  if (!account) throw Error('FIREBASE_CLI_LOGIN_REQUIRED');
  phase = 'authenticate';
  if (!await requireAuth({...account, project, nonInteractive:true}, true)) throw Error('FIREBASE_CLI_LOGIN_REQUIRED');
  console.log('Sesion de Firebase CLI localizada.');
  const releaseName = `projects/${project}/releases/cloud.firestore`;
  async function readActive() {
    phase = 'list-releases';
    const releases = (await rules.listAllReleases(project)).filter(r => r.name === releaseName);
    if (releases.length !== 1 || !releases[0].rulesetName?.startsWith(`projects/${project}/rulesets/`)) throw Error('UNEXPECTED_RELEASE');
    const release = releases[0];
    phase = 'read-active-rules';
    const files = await rules.getRulesetContent(release.rulesetName);
    if (!Array.isArray(files) || files.length !== 1 || typeof files[0]?.content !== 'string') throw Error('UNEXPECTED_RULES_FILES');
    return {release, content:files[0].content};
  }
  const previous = await readActive();
  const state = classify(previous.content, local);
  if (state === 'already-published') {
    console.log('REGLAS VALIDADAS YA PUBLICADAS Y VERIFICADAS. No se modifico nada.');
    return;
  }
  // Save a recovery copy of rule source only, never credentials or documents.
  const dir = join(root,'web','agent-state','rules-validation');
  phase = 'backup-rules';
  mkdirSync(dir,{recursive:true});
  const backup = join(dir, `previous-${sha(previous.content)}.rules`);
  if (existsSync(backup)) {
    if (readFileSync(backup,'utf8') !== previous.content) throw Error('BACKUP_MISMATCH');
  } else writeFileSync(backup,previous.content,{encoding:'utf8',flag:'wx'});
  console.log('Copia de seguridad de las reglas activas:',backup);
  if (state !== 'approved-baseline') throw Error('PRODUCTION_RULES_DIFFER_STOPPED');
  console.log('Reglas activas coinciden con la base local. Se conservan los permisos anteriores.');
  const files = [{name:'firestore.rules',content:local.candidate}];
  phase = 'compile-rules';
  const compiled = await rules.testRuleset(project, files);
  if (compiled.status !== 200 || compiled.body?.issues?.some(i=>i.severity === 'ERROR')) throw Error('REMOTE_COMPILATION_FAILED');
  console.log('Compilacion de reglas en Firebase correcta.');
  if (diagnose) {
    console.log('DIAGNOSTICO DE SOLO LECTURA CORRECTO. No se publicaron reglas.');
    return;
  }
  phase = 'create-ruleset';
  const newName = await rules.createRuleset(project, files);
  if (!newName?.startsWith(`projects/${project}/rulesets/`)) throw Error('UNEXPECTED_NEW_RULESET');
  const recheck = await readActive();
  if (recheck.release.rulesetName !== previous.release.rulesetName || !matches(recheck.content, local.baseline)) throw Error('CONCURRENT_RULES_CHANGE_STOPPED');
  console.log('Publicando exclusivamente las reglas previamente validadas...');
  phase = 'publish-rules';
  await rules.updateRelease(project,newName,'cloud.firestore');
  const active = await readActive();
  if (active.release.rulesetName !== newName || !matches(active.content,local.candidate)) throw Error('PUBLICATION_NOT_VERIFIED');
  writeFileSync(join(dir,'publication.json'),JSON.stringify({project,release:releaseName,previous:previous.release.rulesetName,current:newName,sha256:candidateSHA,verifiedAt:new Date().toISOString()},null,2));
  console.log('REGLAS DE PRODUCCION PUBLICADAS Y VERIFICADAS.');
  console.log('No se modificaron documentos, usuarios, hosting ni indices.');
}

const errors = new Set(['LOCAL_RULES_HASH_MISMATCH','NO_PUBLISH_CONFIRMATION','FIREBASE_CLI_LOGIN_REQUIRED','UNEXPECTED_FIREBASE_CLI','UNEXPECTED_RELEASE','UNEXPECTED_RULES_FILES','BACKUP_MISMATCH','PRODUCTION_RULES_DIFFER_STOPPED','REMOTE_COMPILATION_FAILED','UNEXPECTED_NEW_RULESET','CONCURRENT_RULES_CHANGE_STOPPED','PUBLICATION_NOT_VERIFIED']);
main().catch(e=>{
  console.error('PROCESO NO CONFIRMADO:',errors.has(e?.message)?e.message:'FIREBASE_CLI_OR_NETWORK_ERROR');
  console.error('Etapa:',phase);
  const allowedCodes = new Set(['EPERM','EACCES','ENOENT','MODULE_NOT_FOUND','ERR_MODULE_NOT_FOUND','ETIMEDOUT','ECONNRESET','ECONNREFUSED','ENOTFOUND','EAI_AGAIN','ERR_TLS_CERT_ALTNAME_INVALID','UNABLE_TO_VERIFY_LEAF_SIGNATURE','SELF_SIGNED_CERT_IN_CHAIN']);
  const code = [e?.code,e?.original?.code,e?.cause?.code].find(c=>allowedCodes.has(c));
  if (code) console.error('Codigo de sistema:',code);
  if (Number.isInteger(e?.status) && e.status >= 400 && e.status <= 599) console.error('Estado HTTP:',e.status);
  const safeReasons = new Set(['PERMISSION_DENIED','UNAUTHENTICATED','SERVICE_DISABLED','ACCESS_TOKEN_SCOPE_INSUFFICIENT','USER_PROJECT_DENIED','CONSUMER_INVALID','NOT_FOUND','RESOURCE_EXHAUSTED','INVALID_ARGUMENT','FAILED_PRECONDITION']);
  const status = [e?.context?.body?.error?.status,...(Array.isArray(e?.context?.body?.error?.details)?e.context.body.error.details.map(d=>d?.reason):[])].find(c=>safeReasons.has(c));
  if (status) console.error('Motivo HTTP:',status);
  if (/reauthenticate|credentials (?:are )?no longer valid|invalid_grant|firebase login --reauth/i.test(e?.message??'')) console.error('Motivo: sesion de Firebase CLI caducada o revocada.');
  if (e instanceof TypeError) console.error('Tipo: error de compatibilidad de la CLI.');
  console.error('No repitas el proceso hasta revisar el resultado. Si alcanzo la fase de publicacion, hay que comprobar primero la version activa.');
  process.exitCode=1;
});
