import { execFileSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
const web=fileURLToPath(new URL('../',import.meta.url));
const state=resolve(web,'agent-state');
mkdirSync(state,{recursive:true});
const staging=mkdtempSync(join(state,'cloud-stage-'));
const files={
  'package.json':'package.json','package-lock.json':'package-lock.json',
  'deploy/cloud-job.mjs':'deploy/cloud-job.mjs','deploy/cloud-job.test.mjs':'deploy/cloud-job.test.mjs',
  'src/beneficios.json':'src/beneficios.json',
  'deploy/github-agent.yml.example':'.github/workflows/trackmaster-agent.yml'
};
try {
  for(const [source,dest] of Object.entries(files)) {
    const target=join(staging,dest);mkdirSync(dirname(target),{recursive:true});copyFileSync(join(web,source),target);
  }
  const output=join(state,'trackmaster-cloud.tar.gz');
  const names=Object.values(files);
  execFileSync('tar',['-czf',output,...names],{cwd:staging});
  const list=execFileSync('tar',['-tzf',output],{encoding:'utf8'}).trim().split(/\r?\n/);
  if(list.length!==names.length||list.some(x=>!names.includes(x))) throw Error('Unexpected archive contents');
  console.log('agent-state/trackmaster-cloud.tar.gz',list.length,'allowlisted files');
} finally {
  if(dirname(staging)===state && staging.startsWith(join(state,'cloud-stage-'))) rmSync(staging,{recursive:true,force:true});
}
