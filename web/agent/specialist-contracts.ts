import { TTS_MODEL, TTS_TEST, speechRequest, readSpeechWav } from './report-tts.ts';
import { decisionRequestForFacts, readDecisionChoice } from '../src/task-priority.ts';
import { gemmaRequest, parseGemmaReview, syntheticGemmaFacts } from './gemma-review.ts';
// Explicit opt-in diagnostic contracts. Never accept user input or source data.
export const SPECIALIST_MODELS = {
  'gemini-decision-2': 'classification', 'gemini-decision-1': 'classification',
  'gemma-4-26b-a4b-it': 'aggregation', 'gemma-4-31b-it': 'aggregation',
  'gemini-helium': 'planning', 'gemini-4-hydrogen': 'planning', 'gemini-3.8-flash': 'planning', 'gemini-3.6-flash':'planning',
  'gemini-embedding-2':'embedding', [TTS_MODEL]:'speech'
} as const;
export type SpecialistModel=keyof typeof SPECIALIST_MODELS;
export function isSpecialistModel(value:unknown):value is SpecialistModel {return typeof value==='string'&&Object.hasOwn(SPECIALIST_MODELS,value);}

function jsonText(x:any) {
  const parts=x.candidates?.[0]?.content?.parts??x.outputs??x.steps?.filter((s:any)=>s.type==='model_output').at(-1)?.content;
  const text=x.output_text??x.response??parts?.filter((p:any)=>!p.thought).map((p:any)=>p.text).join('');
  if(typeof text!=='string'||text.length>2000)throw Error('invalid');
  return JSON.parse(text.trim().replace(/^```(?:json)?\s*|\s*```$/g,''));
}
export function specialistCase(model:SpecialistModel) {
  const role=SPECIALIST_MODELS[model];
  if(role==='speech')return {endpoint:'interactions',body:speechRequest(TTS_TEST),parse:(x:any)=>{readSpeechWav(x);return true;}};
  if(role==='embedding')return {
    endpoint:'models/'+model+':embedContent',body:{model:'models/'+model,content:{parts:[{text:'Caso ficticio: un periodo con tareas completadas y sesiones de enfoque.'}]},outputDimensionality:768},
    parse:(x:any)=>{const v=x.embedding?.values;if(!Array.isArray(v)||v.length!==768||!v.every((n:unknown)=>typeof n==='number'&&Number.isFinite(n))||!v.some((n:number)=>n!==0))throw Error('invalid');return true;}
  };
  if(role==='classification') return {
    endpoint:'decisions',body:decisionRequestForFacts(model as 'gemini-decision-1'|'gemini-decision-2',{done:false,timing:'today'}),
    parse:(x:any)=>{const a=readDecisionChoice(x);if(a?.choice!=='urgent')throw Error('invalid');return true;}
  };
  if(role==='aggregation')return {...gemmaRequest(model,syntheticGemmaFacts),parse:(x:any)=>{parseGemmaReview(x,syntheticGemmaFacts);return true;}};
  const aggregation=false;
  const prompt=aggregation?'Caso ficticio: tareas A terminada, B pendiente, C terminada, D pendiente, E terminada. Devuelve solo JSON con las claves completed y pending y sus conteos enteros. No añadas texto.':'Caso ficticio: dispones de 45 minutos. Tareas A:50 min, prioridad 2; B:25 min, prioridad 3; C:20 min, prioridad 2; D:30 min, prioridad 1. Maximiza la suma de prioridades sin superar 45 minutos, sin dividir tareas. Devuelve solo JSON con selected (lista de letras) y minutes (total entero).';
  const interaction=model==='gemini-helium'||model==='gemini-4-hydrogen';
  return {endpoint:interaction?'interactions':'models/'+model+':generateContent',body:interaction?{model,input:prompt,store:false}:{contents:[{parts:[{text:prompt}]}],generationConfig:{maxOutputTokens:aggregation?256:1024}},
    parse:(x:any)=>{const a=jsonText(x);if(!a||typeof a!=='object'||Array.isArray(a))throw Error('invalid');
      if(aggregation ? Object.keys(a).length!==2||a.completed!==3||a.pending!==2 : Object.keys(a).length!==2||a.minutes!==45||!Array.isArray(a.selected)||a.selected.length!==2||!a.selected.includes('B')||!a.selected.includes('C'))throw Error('invalid');return true;}};
}
