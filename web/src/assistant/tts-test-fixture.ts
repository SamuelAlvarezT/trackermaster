// Synthetic PCM fixture for local format tests only; no TTS API request.
export function speechResponse(){
  const b=Buffer.alloc(44+4800);
  b.write('RIFF',0);b.writeUInt32LE(b.length-8,4);b.write('WAVEfmt ',8);
  b.writeUInt32LE(16,16);b.writeUInt16LE(1,20);b.writeUInt16LE(1,22);
  b.writeUInt32LE(24000,24);b.writeUInt32LE(48000,28);b.writeUInt16LE(2,32);b.writeUInt16LE(16,34);
  b.write('data',36);b.writeUInt32LE(4800,40);b[44]=1;
  return {status:'completed',steps:[{type:'model_output',content:[{type:'audio',mime_type:'audio/wav',data:b.toString('base64')}]}]};
}
