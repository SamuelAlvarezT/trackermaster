import { describe,expect,it,vi,afterEach } from 'vitest';
import { mkdtempSync,rmSync,readFileSync,writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { intelligence, nearest, safeContext, validate, quotaDay } from '../../agent/intelligence';
import { answer, forecast, followUp } from './Center';
import { type Report } from './engine';
import { validateLive } from '../../agent/validate-live';
import { geminiPreflight, plausibleGeminiKey, networkStatus } from '../../agent/gemini-diagnostics';
const rows=()=>[4,3,2,1].map(n=>({
  id:String(n),cadence:'daily',periodStart:'2026-12-0'+n,periodEnd:'2026-12-0'+n,coverage:'complete',phase:'final',
  evidence:[],summary:'original',metrics:{focusSeconds:n*60,tasks:{planned:2,completed:1},money:{private:'private'}},
} as unknown as Report));
const dirs:string[]=[];
function dir(){const d=mkdtempSync(join(tmpdir(),'tm-'));dirs.push(d);return d;}
afterEach(()=>{vi.useRealTimers();vi.unstubAllGlobals();for(const d of dirs.splice(0))rmSync(d,{recursive:true,force:true});});
describe('Centro de IA',()=>{
 it('excluye finanzas y texto privado',()=>{expect(JSON.stringify(safeContext(rows()[0]))).not.toMatch(/private|original|money/);});
 it('rechaza valores de runtime manipulados antes de cualquier solicitud externa',async()=>{
   const request=vi.fn();vi.stubGlobal('fetch',request);
   const d=dir();
   const cases=[
     {...rows()[0],cadence:'PRIVATE-CADENCE'},
     {...rows()[0],metrics:{...rows()[0].metrics,tasks:{planned:2,completed:'PRIVATE-TASK'}}},
     {...rows()[0],evidence:[{completed:1,eligible:2,unknown:'PRIVATE-HABIT'}]},
     {...rows()[0],metrics:{...rows()[0].metrics,focusSeconds:Infinity}},
     {...rows()[0],comparison:{focusSecondsDelta:'PRIVATE-DELTA'}}
   ] as unknown as Report[];
   for(const r of cases){expect(()=>safeContext(r)).toThrow(); const ai=intelligence(d,'x',{dailyLimit:6,compare:true,memory:true,analyst:true},'test'); expect((await ai.review(r)).variants).toEqual([]); expect(ai.count()).toBe(0); expect(r.summary).toBe('original');}
   expect(request).not.toHaveBeenCalled();
 });
 it('rechaza cifras y acciones repetidas',()=>{
   expect(()=>validate('{"summary":"99%","actions":[]}')).toThrow();
   expect(()=>validate('{"summary":"Prueba","actions":["Lee","lee"]}')).toThrow();
 });
 it('pronostica solo con cobertura completa',()=>{
   const r=rows();expect(forecast(r)?.minutes).toBe(3); r[1].coverage='partial'; expect(forecast(r)).toBeUndefined();
 });
 it('mantiene el tema al preguntar por el periodo anterior',()=>{
   const r=rows();
   const topic=followUp('¿Cuánto enfoque?', '',r[0],r).topic;
   expect(followUp('¿Y el anterior?',topic,r[0],r).text).toContain('3 min');
   expect(followUp('¿Y el anterior?',topic,r[3],r).text).toContain('No hay');
 });
 it('consulta sin red',()=>expect(answer('tareas',rows()[0],[])).toContain('1 de 2'));
 it('ordena similitud y excluye el mismo periodo',()=>{
   expect(nearest(['a','b','c'].map((id,i)=>({id,hash:'',vector:[i,1]})),[1,0],'c')[0].id).toBe('b');
 });
 it('conserva el informe ante 429 y respeta el contador tras reinicio',async()=>{
   const path=dir(),r=rows()[0];
   const request=vi.fn(async()=>({ok:false,status:429}));vi.stubGlobal('fetch',request);
   await intelligence(path,'x',{dailyLimit:1},'test').review(r);
   await intelligence(path,'x',{dailyLimit:1},'test').review(r);
   expect(request).toHaveBeenCalledTimes(1);expect(r.summary).toBe('original');
 });
 it('solo reintenta el 429 temporal, con espera creciente y como máximo cuatro intentos',async()=>{
   vi.useFakeTimers();
   const times:number[]=[];
   const quotaError=(quotaId:string)=>({error:{status:'RESOURCE_EXHAUSTED',message:'Check your plan and billing details',
     details:[{'@type':'type.googleapis.com/google.rpc.QuotaFailure',violations:[{quotaId}]}]}});
   const request=vi.fn(async()=>{times.push(Date.now());return {ok:false,status:429,
     json:async()=>quotaError('GenerateRequestsPerMinutePerProjectPerModel')};});
   vi.stubGlobal('fetch',request);
   const runner=intelligence(dir(),'x',{model:'gemini-3.5-flash-lite',dailyLimit:8},'test');
   const review=runner.review(rows()[0]);
   await vi.runAllTimersAsync();
   expect((await review).variants).toEqual([]);
   expect(runner.count()).toBe(4);
   expect(times.slice(1).map((time,index)=>time-times[index])).toEqual([6000,12000,24000]);
   request.mockClear();
   request.mockResolvedValue({ok:false,status:429,json:async()=>quotaError('GenerateRequestsPerDayPerProjectPerModel')});
   await intelligence(dir(),'x',{dailyLimit:8},'test').review(rows()[0]);
   expect(request).toHaveBeenCalledTimes(1);
 });
 it('compara dos respuestas y contabiliza tokens',async()=>{
   const reply='{"summary":"Avanza con calma","actions":["Revisa la agenda"]}';
   vi.stubGlobal('fetch',async()=>({ok:true,json:async()=>({output_text:reply,usageMetadata:{promptTokenCount:12}})}));
   const ai=intelligence(dir(),'x',{advancedModel:'gemini-helium',compare:true},'test');
   expect((await ai.review(rows()[0])).variants).toHaveLength(2);
   expect(ai.meter().models['gemini-helium'].input).toBe(12);
 });
 it('usa los modelos Lite en el resumen diario sin gastar una solicitud del modelo avanzado',async()=>{
   const request=vi.fn(async(url:string)=>url.includes('gemini-3.5-flash-lite')?
     {ok:false,status:503,json:async()=>({})}:
     {ok:true,json:async()=>({output_text:'{"summary":"Avance parcial","actions":["Revisa la agenda"]}'})});
   vi.stubGlobal('fetch',request);
   const ai=intelligence(dir(),'x',{model:'gemini-3.5-flash-lite',advancedModel:'gemini-3.8-flash',
     fallbackModel:'gemini-3.1-flash-lite'},'test');
   expect((await ai.review(rows()[0])).variants.map(v=>v.model)).toEqual(['gemini-3.1-flash-lite']);
   expect(request.mock.calls.map(c=>c[0])).toEqual([
     expect.stringContaining('gemini-3.5-flash-lite'),expect.stringContaining('gemini-3.1-flash-lite')]);
 });
 it('prioriza Flash avanzado en segundo plano y no compara si la primera respuesta es valida',async()=>{
   const request=vi.fn(async(_url:string)=>({ok:true,json:async()=>({output_text:'{"summary":"Avance parcial","actions":["Revisa la agenda"]}'})}));
   vi.stubGlobal('fetch',request);
   const ai=intelligence(dir(),'x',{model:'gemini-3.5-flash-lite',advancedModel:'gemini-3.8-flash',
     fallbackModel:'gemini-3.1-flash-lite'},'test');
   expect((await ai.review({...rows()[0],cadence:'weekly'})).variants.map(v=>v.model)).toEqual(['gemini-3.8-flash']);
   expect(request).toHaveBeenCalledTimes(1);
 });
 it('reinicia el presupuesto a medianoche del Pacífico y conserva el resumen',async()=>{
   vi.useFakeTimers();vi.setSystemTime(new Date('2026-12-24T07:59:00Z'));
   const path=dir();
   vi.stubGlobal('fetch',async()=>({ok:false,status:429}));
   await intelligence(path,'x',{},'test').review(rows()[0]);
   vi.setSystemTime(new Date('2026-12-24T08:01:00Z'));
   const meter=intelligence(path,'x',{},'test').meter();
   expect(meter.calls).toBe(0);expect(meter.history?.[0].calls).toBe(1);
 });
 it('no transmite datos con el cupo cerrado',async()=>{
   const request=vi.fn();vi.stubGlobal('fetch',request);
   await intelligence(dir(),'x',{dailyLimit:0,memory:true,analyst:true},'test').review(rows()[0]);
   expect(request).not.toHaveBeenCalled();
 });
 it('Ollama se conecta solo a loopback y no recibe credenciales',async()=>{
   const request=vi.fn(async(_url:string,_options:unknown)=>({ok:false,status:503}));vi.stubGlobal('fetch',request);
   await intelligence(dir(),'x',{model:'ollama',localModel:'local'},'private-key').review(rows()[0]);
   expect(request.mock.calls[0][0]).toMatch(/^http:\/\/127\.0\.0\.1:/);
   expect(JSON.stringify(request.mock.calls)).not.toContain('private-key');
 });
 it('la prueba real utiliza el presupuesto vigente, solo datos ficticios y guarda resultados sin clave',async()=>{
   const path=dir();
   const response='{"summary":"El periodo es parcial","actions":["Prioriza las tareas pendientes"]}';
   const key='fake-test-key-not-real-12345';
   const request=vi.fn(async(_url:string,options:unknown)=>({ok:true,json:async()=>((options as RequestInit).method==='GET'?{models:[]}:{output_text:response,usageMetadata:{promptTokenCount:20,candidatesTokenCount:10}})}));
   vi.stubGlobal('fetch',request);
   const result=await validateLive(path,{dailyLimit:2},key,{connected:true});
   expect(request).toHaveBeenCalledTimes(3); // metadata GET + two synthetic POSTs
   expect(result.preflight.status).toBe('ok');
   expect(result.models.filter(m=>m.valid)).toHaveLength(2);
   expect(result.models.filter(m=>!m.attempted)).toHaveLength(3);
   const receipt=readFileSync(join(path,'live-validation.json'),'utf8');
   expect(receipt).not.toContain(key);
   expect(JSON.parse(receipt).syntheticOnly).toBe(true);
   expect(JSON.stringify(request.mock.calls[1][1])).toContain('partial');
 });
 it('omite todas las solicitudes cuando la clave es incompleta',async()=>{
   const request=vi.fn();vi.stubGlobal('fetch',request);
   const result=await validateLive(dir(),{},'x',{connected:true});
   expect(plausibleGeminiKey('x')).toBe(false);
   expect(result.preflight.status).toBe('invalid-key-format');
   expect(request).not.toHaveBeenCalled();
   expect(result.models.every(m=>!m.attempted)).toBe(true);
 });
 it('diagnostica el error de transporte sin exponer el mensaje ni gastar cupo de generacion',async()=>{
   const path=dir(), key='fake-test-key-not-real-12345';
   const error=new TypeError('private error message '+key,{cause:{code:'EACCES'}});
   const request=vi.fn(async()=>{throw error;});vi.stubGlobal('fetch',request);
   const result=await validateLive(path,{},key,{connected:true});
   expect(result.preflight.status).toBe('network:EACCES');
   expect(request).toHaveBeenCalledTimes(1);
   expect(result.models.every(m=>!m.attempted)).toBe(true);
   expect(readFileSync(join(path,'live-validation.json'),'utf8')).not.toContain(key);
   expect(networkStatus({code:key})).toBe('network:unknown');
 });
 it('distingue errores de autenticacion sin repetir generacion ni registrar mensajes del proveedor',async()=>{
   const key='fake-test-key-not-real-12345';
   vi.stubGlobal('fetch',vi.fn(async()=>new Response(JSON.stringify({error:{status:'UNAUTHENTICATED',message:key,details:[{reason:'ACCESS_TOKEN_TYPE_UNSUPPORTED'}]}}),{status:401})));
   expect((await geminiPreflight(key)).status).toBe('HTTP 401:ACCESS_TOKEN_TYPE_UNSUPPORTED');
 });
 it('prioriza modelos pendientes cuando quedan cuatro reintentos y conserva la evidencia',async()=>{
   const path=dir(), key='fake-test-key-not-real-12345';
   writeFileSync(join(path,'meter.json'),JSON.stringify({day:quotaDay(),calls:6,models:{'gemini-3.5-flash-lite':{calls:2,valid:1,input:20,output:10,ms:100,limited:0,last:'ok'}}}));
   const request=vi.fn(async(_url:string,options:RequestInit)=>({ok:true,json:async()=>options.method==='GET'?{models:[]}:{output_text:'{"summary":"Periodo parcial","actions":["Revisa las tareas"]}'}}));
   vi.stubGlobal('fetch',request);
   const result=await validateLive(path,{dailyLimit:6},key,{connected:true},true);
   expect(result.models.filter(m=>m.valid).map(m=>m.model)).toEqual(['gemini-helium','gemini-3.8-flash','gemini-4-hydrogen','gemini-3.1-flash-lite']);
   expect(result.models.find(m=>m.model==='gemini-3.5-flash-lite')?.status).toBe('previously-validated-today');
   expect(request).toHaveBeenCalledTimes(5);
   expect(JSON.parse(readFileSync(join(path,'live-validation-history.json'),'utf8'))).toHaveLength(1);
 });
 it('reserva las tres solicitudes restantes para modelos menos probados y continua tras un timeout',async()=>{
   const path=dir(), key='fake-test-key-not-real-12345';
   const counter=(calls:number,valid=0,last='network')=>({calls,valid,input:0,output:0,ms:0,limited:0,last});
   writeFileSync(join(path,'meter.json'),JSON.stringify({day:quotaDay(),calls:7,models:{
     'gemini-3.5-flash-lite':counter(2,1,'ok'),'gemini-helium':counter(2,0,'network:timeout'),
     'gemini-3.8-flash':counter(1),'gemini-4-hydrogen':counter(1),'gemini-3.1-flash-lite':counter(1)
   }}));
   const request=vi.fn(async(url:string,options:RequestInit)=>{
     if(options.method==='GET') return {ok:true,json:async()=>({models:[]})};
     if(url.endsWith('/interactions')) throw new DOMException('private timeout','TimeoutError');
     return {ok:true,json:async()=>({output_text:'{"summary":"Periodo parcial","actions":["Revisa las tareas"]}'})};
   });
   vi.stubGlobal('fetch',request);
   const result=await validateLive(path,{dailyLimit:6},key,{connected:true},true);
   expect(result.models.filter(m=>m.attempted).map(m=>m.model)).toEqual(['gemini-3.8-flash','gemini-4-hydrogen','gemini-3.1-flash-lite']);
   expect(result.models.find(m=>m.model==='gemini-4-hydrogen')?.status).toBe('network:timeout');
   expect(result.models.find(m=>m.model==='gemini-helium')?.status).toBe('previously-timed-out-today');
   expect(result.models.find(m=>m.model==='gemini-3.5-flash-lite')?.status).toBe('previously-validated-today');
   expect(request).toHaveBeenCalledTimes(4);
   expect(JSON.parse(readFileSync(join(path,'meter.json'),'utf8')).calls).toBe(10);
 });
 it('detiene solicitudes ante un error general de red y registra todos los modelos omitidos',async()=>{
   const path=dir(), key='fake-test-key-not-real-12345';
   const request=vi.fn(async(_url:string,options:RequestInit)=>{
     if(options.method==='GET') return {ok:true,json:async()=>({models:[]})};
     throw new TypeError('private error',{cause:{code:'ENOTFOUND'}});
   });
   vi.stubGlobal('fetch',request);
   const result=await validateLive(path,{dailyLimit:6},key,{connected:true},true);
   expect(result.models).toHaveLength(5);
   expect(result.models.filter(m=>m.status==='skipped-after:network:ENOTFOUND')).toHaveLength(4);
   expect(request).toHaveBeenCalledTimes(2);
 });
});
