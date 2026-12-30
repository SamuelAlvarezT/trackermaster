import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { mkdirSync } from 'node:fs';
const cwd=fileURLToPath(new URL('../',import.meta.url));
const files=['package.json','package-lock.json','agent/cli.ts','agent/intelligence.ts','agent/gemini-diagnostics.ts','agent/validate-live.ts','agent/pilot.ts','agent/pilot-create.ts','agent/daily-comparison.ts','agent/pilot-ai.ts','agent/meter-sync.ts','agent/specialist-contracts.ts','agent/specialist-validation.ts','agent/specialist-routing.ts','agent/semantic-memory.ts','agent/antigravity.ts','agent/report-tts.ts','agent/config.example.json',
  'agent/brave-advice.ts','src/assistant/engine.ts','src/digital-context/brave-advice.ts','src/task-priority.ts','src/beneficios.json','deploy/install.sh','deploy/bootstrap-node.sh','deploy/trackmaster.timer','deploy/trackmaster.service','deploy/trackmaster-health.service'];
mkdirSync(cwd+'/agent-state',{recursive:true});
const output='agent-state/trackmaster-linux.tar.gz';
execFileSync('tar',['-czf',output,...files],{cwd});
const list=execFileSync('tar',['-tzf',output],{cwd,encoding:'utf8'}).trim().split(/\r?\n/);
if(list.length!==files.length || list.some(f=>!files.includes(f))) throw Error('Contenido inesperado');
console.log(output,list.length);
