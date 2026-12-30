// Retry pending publications under the same Windows user that protected the credentials.
import {readFileSync,writeFileSync,mkdirSync,existsSync} from 'node:fs';
import {resolve} from 'node:path';
import {execFileSync} from 'node:child_process';
import {createHash} from 'node:crypto';
const web=resolve(import.meta.dirname,'..');
const file=readFileSync(resolve(web,'src/beneficios.json'));
const digest=createHash('sha256').update(file).digest('hex');
const state=resolve(web,'agent-state');
const receipt=resolve(state,'beneficios.sha256');
// Activate the least-privilege publisher only after a successful local health check.
// Once activated, never fall back to the broader personal-report agent on errors.
const dedicated=existsSync(resolve(state,'catalog-onboarding/local-health.json'));
if (!dedicated && !process.argv.includes('--force') && existsSync(receipt) && readFileSync(receipt,'utf8')===digest) process.exit(0);
execFileSync(process.execPath,[resolve(import.meta.dirname,'beneficios.mjs'),'--check'],{cwd:web,stdio:'inherit'});
if(dedicated) {
  // Check the active dataset every time, even when the local content hash is unchanged.
  execFileSync(process.execPath,['agent/catalog-local.mjs','benefits'],{cwd:web,stdio:'inherit',timeout:90000,windowsHide:true});
} else {
  execFileSync(process.execPath,['--experimental-strip-types','agent/cli.ts','benefits'],{cwd:web,stdio:'inherit',timeout:90000});
}
mkdirSync(state,{recursive:true});
writeFileSync(receipt,digest);
