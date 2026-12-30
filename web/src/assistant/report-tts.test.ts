import { describe, expect, it, vi } from 'vitest';
import { readSpeechWav, reportSpeech, speechRequest, TTS_MODEL, TTS_TEST } from '../../agent/report-tts.ts';
import { intelligence, quotaDay } from '../../agent/intelligence.ts';
import { mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { Report } from './engine.ts';

function testReport():Report {
  return {cadence:'weekly',phase:'final',coverage:'partial',summary:'PRIVATE-SUMMARY',actions:['PRIVATE-ACTION'],
    metrics:{tasks:{planned:5,completed:3,unknown:1},focusSeconds:1800,money:{PRIVATE_FINANCE:1},writingDays:3},
    evidence:[{completed:2,eligible:3,unknown:1,alias:'PRIVATE-HABIT'}]} as unknown as Report;
}
import { speechResponse } from './tts-test-fixture';
describe('report speech',()=>{
  it('narrrates only numeric aggregates with uncertainty',()=>{
    const text=reportSpeech(testReport());
    expect(text).toContain('Datos parciales');expect(text).toContain('30 minutos');expect(text).toContain('2 de 3');
    expect(text).not.toContain('PRIVATE');
    expect(JSON.stringify(speechRequest(text))).not.toContain('PRIVATE');
  });
  it('rejects corrupt and impossible numbers',()=>{
    const r=testReport();r.metrics.tasks.completed=10;
    expect(()=>reportSpeech(r)).toThrow();
    r.metrics.tasks.completed=3;r.evidence[0].completed=4;
    expect(()=>reportSpeech(r)).toThrow();
  });
  it('requests a single built-in voice, no tools or source context',()=>{
    const request=speechRequest(TTS_TEST);expect(request.model).toBe('gemini-3.8-flash-tts');
    expect(request.store).toBe(false);expect(request.response_format.mime_type).toBe('audio/wav');
    expect(request.generation_config.speech_config).toEqual([{voice:'Kore'}]);
  });
  it('accepts bounded PCM WAV, not text or incomplete responses',()=>{
    const x=speechResponse();expect(readSpeechWav(x).length).toBe(4844);
    expect(()=>readSpeechWav({...x,status:'in_progress'})).toThrow();
    x.steps[0].content[0].data=Buffer.from('not audio').toString('base64');
    expect(()=>readSpeechWav(x)).toThrow();
  });
  it('allows real report speech only after a valid synthetic receipt and manual opt-in',async()=>{
    const dir=mkdtempSync(join(tmpdir(),'tm-tts-')),day=quotaDay();
    try{
      writeFileSync(join(dir,'meter.json'),JSON.stringify({day,calls:0,models:{},history:[]}));
      const request=vi.fn(async()=>new Response(JSON.stringify(speechResponse()),{status:200}));
      vi.stubGlobal('fetch',request);
      const opts={manualTts:true,networkEnabled:true,dailyLimit:5,quotaDayGuard:day};
      expect(await intelligence(dir,'fake',opts,'fictional-key').speakReport(testReport())).toBeUndefined();
      expect(request).not.toHaveBeenCalled();
      writeFileSync(join(dir,'specialist-'+day+'-'+TTS_MODEL+'.json'),JSON.stringify({model:TTS_MODEL,role:'speech',quotaDay:day,syntheticOnly:true,modelCalls:1,valid:true,status:'validated',providerStatus:'ok'}));
      expect(await intelligence(dir,'fake',{...opts,manualTts:false},'fictional-key').speakReport(testReport())).toBeUndefined();
      const ai=intelligence(dir,'fake',opts,'fictional-key');
      expect((await ai.speakReport(testReport()))?.length).toBe(4844);
      expect(ai.count()).toBe(1);expect(request).toHaveBeenCalledTimes(1);
      expect(await ai.speakReport(testReport())).toBeUndefined();
    }finally{vi.unstubAllGlobals();rmSync(dir,{recursive:true,force:true});}
  });
});
