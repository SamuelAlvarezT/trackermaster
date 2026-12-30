import type { Report } from '../src/assistant/engine.ts';

export const TTS_MODEL='gemini-3.8-flash-tts';
export const TTS_TEST='Esta es una prueba de voz de TrackMaster. Todo está listo para continuar.';
const integer=(v:unknown):v is number=>typeof v==='number'&&Number.isSafeInteger(v)&&v>=0&&v<=10000000;
// Only fixed labels and verified aggregate numbers. Never serialize narrative,
// IDs, notes, habit titles, financial data or diary entries.
export function reportSpeech(r:Report):string {
  if(!['daily','weekly','monthly'].includes(r.cadence))throw Error('TTS_REPORT_INVALID');
  const cadence={daily:'diario',weekly:'semanal',monthly:'mensual'}[r.cadence];
  if(!cadence||!['final','provisional'].includes(r.phase)||!['complete','partial'].includes(r.coverage)||!Array.isArray(r.evidence)||r.evidence.length>2000)throw Error('TTS_REPORT_INVALID');
  const {planned,completed,unknown}=r.metrics.tasks;
  if(!integer(planned)||!integer(completed)||completed>planned||(unknown!==undefined&&(!integer(unknown)||completed+unknown>planned))||!integer(r.metrics.focusSeconds))throw Error('TTS_REPORT_INVALID');
  let done=0,eligible=0,missing=0;
  for(const e of r.evidence){
    if(!integer(e.completed)||!integer(e.eligible)||!integer(e.unknown)||e.completed>e.eligible)throw Error('TTS_REPORT_INVALID');
    done+=e.completed;eligible+=e.eligible;missing+=e.unknown;
  }
  if(![done,eligible,missing].every(integer))throw Error('TTS_REPORT_INVALID');
  return [
    'Resumen '+cadence+' de TrackMaster.',
    r.phase==='provisional'?'Periodo provisional; los resultados pueden cambiar.':'Periodo cerrado.',
    r.coverage==='partial'||missing>0||(unknown??0)>0?'Datos parciales. Los registros sin evidencia no se consideran cumplidos ni fallidos.':'',
    'Tareas a tiempo: '+completed+' de '+planned+' programadas.',
    unknown?'Tareas sin evidencia suficiente: '+unknown+'.':'',
    eligible?'Hábitos: '+done+' de '+eligible+' compromisos evaluables cumplidos.':'Sin compromisos de hábitos evaluables.',
    missing?'Compromisos de hábitos sin evidencia: '+missing+'.':'',
    'Enfoque: '+Math.round(r.metrics.focusSeconds/60)+' minutos registrados.'
  ].filter(Boolean).join(' ');
}
export function speechRequest(text:string) {
  if(typeof text!=='string'||!text.trim()||text.length>650)throw Error('TTS_TEXT_INVALID');
  return {model:TTS_MODEL,store:false,input:[{type:'user_input',content:[{type:'text',text,annotations:[{type:'speech_metadata',style:'clear, calm, natural Spanish narration'}]}]}],
    response_format:{type:'audio',mime_type:'audio/wav'},generation_config:{speech_config:[{voice:'Kore'}]}};
}
// Strict bounded RIFF/PCM parser; a random binary response is not a valid clip.
export function readSpeechWav(x:any):Buffer {
  if(x?.status!=='completed')throw Error('invalid');
  const steps=Array.isArray(x.steps)?x.steps:[];
  const parts=steps.filter((s:any)=>s?.type==='model_output'&&Array.isArray(s.content)).flatMap((s:any)=>s.content).filter((p:any)=>p?.type==='audio');
  const part=parts.length===1?parts[0]:undefined;
  if(!part||part.mime_type!=='audio/wav'||typeof part.data!=='string'||part.data.length>4800000||!(/^[A-Za-z0-9+/]+={0,2}$/.test(part.data)))throw Error('invalid');
  const b=Buffer.from(part.data,'base64');
  if(b.length<44||b.length>3600000||b.toString('ascii',0,4)!=='RIFF'||b.toString('ascii',8,12)!=='WAVE'||b.readUInt32LE(4)!==b.length-8)throw Error('invalid');
  let fmt=false,data=false;
  for(let at=12;at+8<=b.length;){
    const kind=b.toString('ascii',at,at+4),size=b.readUInt32LE(at+4),end=at+8+size;
    if(end>b.length||end+(size%2)>b.length)throw Error('invalid');
    if(kind==='fmt '){
      if(fmt||size<16||b.readUInt16LE(at+8)!==1||b.readUInt16LE(at+10)!==1||b.readUInt32LE(at+12)!==24000||b.readUInt32LE(at+16)!==48000||b.readUInt16LE(at+20)!==2||b.readUInt16LE(at+22)!==16)throw Error('invalid');
      fmt=true;
    }
    if(kind==='data'){
      if(data||size<4800||size%2!==0||!b.subarray(at+8,end).some(v=>v!==0))throw Error('invalid');
      data=true;
    }
    at=end+(size%2);
    if(at===b.length){if(!fmt||!data)throw Error('invalid');return b;}
  }
  throw Error('invalid');
}
