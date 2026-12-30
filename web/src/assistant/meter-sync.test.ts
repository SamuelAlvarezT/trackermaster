import { describe, expect, it, vi } from 'vitest';
import type { Firestore } from 'firebase/firestore';
import { assertMeterAdvance, sanitizeMeter, syncMeter } from '../../agent/meter-sync';
import { quotaDay } from '../../agent/intelligence';

const mocks=vi.hoisted(()=>({tx:vi.fn(),set:vi.fn(),server:vi.fn()}));
vi.mock('firebase/firestore',()=>({doc:(_db:unknown,...path:string[])=>path.join('/'),runTransaction:mocks.tx,getDocFromServer:mocks.server,serverTimestamp:()=> 'server-timestamp'}));
const today=quotaDay();
const yesterday=new Date(Date.parse(today+'T00:00Z')-86400000).toISOString().slice(0,10);
const counter={calls:2,valid:1,input:100,output:20,ms:400,limited:0,last:'HTTP 503:PRIVATE_REASON'};
const raw={day:today,calls:2,models:{'gemini-3.5-flash-lite':counter},history:[{day:yesterday,calls:3,valid:2,tokens:90}],private:'PRIVATE_DATA'};
const snap=sanitizeMeter(raw,6);

describe('meter-only synchronization',()=>{
  it('allows only known models and safe metrics; unknown fields/error text never leave the local ledger',()=>{
    expect(snap).toMatchObject({day:today,cap:6,calls:2,models:{'gemini-3.5-flash-lite':{last:'HTTP 503'}}});
    expect(JSON.stringify(snap)).not.toContain('PRIVATE');
    for(const bad of [{...raw,calls:1},{...raw,models:{'PRIVATE_NAME':counter}},{...raw,models:{'gemini-3.5-flash-lite':{...counter,valid:3}}},{...raw,history:[...raw.history,...raw.history]}]) expect(()=>sanitizeMeter(bad,6)).toThrow('METER_INVALID');
    expect(()=>sanitizeMeter(raw,121)).toThrow('METER_INVALID');
  });
  it('allows same-day increments but refuses a newer or incompatible remote ledger',()=>{
    const prior=sanitizeMeter({...raw,calls:1,models:{'gemini-3.5-flash-lite':{...counter,calls:1,valid:0,input:0,output:0,ms:100}}},6);
    expect(()=>assertMeterAdvance(snap,prior)).not.toThrow();
    expect(()=>assertMeterAdvance(prior,snap)).toThrow('METER_REMOTE_CONFLICT');
    expect(()=>assertMeterAdvance(snap,{...snap,history:[{...snap.history[0],tokens:91}]})).toThrow('METER_REMOTE_CONFLICT');
    const old=sanitizeMeter({day:yesterday,calls:3,history:[],models:{'gemini-3.5-flash-lite':{...counter,calls:3,valid:2,input:80,output:10}}},6);
    expect(()=>assertMeterAdvance(snap,old)).not.toThrow();
    expect(()=>assertMeterAdvance(old,snap)).toThrow('METER_REMOTE_CONFLICT');
  });
  it('writes only meter and sync timestamp, preserves state, verifies remote, and is idempotent',async()=>{
    const old={status:'ok',leaseUntil:0,reads:17};
    let state:Record<string,unknown>={...old};
    mocks.set.mockClear();
    mocks.set.mockImplementation((_path:string,value:Record<string,unknown>)=>{state={...state,...value};});
    mocks.tx.mockImplementation(async(_db,cb)=>cb({get:async(path:string)=>({data:()=>path.endsWith('/meta/sync')?{datasetId:'dataset'}:state}),set:mocks.set}));
    mocks.server.mockImplementation(async()=>({data:()=>state}));
    expect(await syncMeter({} as Firestore,'owner','dataset',snap)).toMatchObject({synced:true,wrote:true,calls:2,modelCalls:0,reportsWritten:0});
    expect(mocks.set).toHaveBeenCalledExactlyOnceWith('users/owner/datasets/dataset/agentState/current',{meter:snap,meterSyncedAt:'server-timestamp'},{mergeFields:['meter','meterSyncedAt']});
    expect(state).toMatchObject(old);
    expect(await syncMeter({} as Firestore,'owner','dataset',snap)).toMatchObject({synced:true,wrote:false});
    expect(mocks.set).toHaveBeenCalledTimes(1);
    state.leaseUntil=Date.now()+60_000;
    await expect(syncMeter({} as Firestore,'owner','dataset',snap)).rejects.toThrow('METER_BUSY');
    expect(mocks.set).toHaveBeenCalledTimes(1);
    state.leaseUntil=0; mocks.server.mockResolvedValueOnce({data:()=>({meter:null})});
    await expect(syncMeter({} as Firestore,'owner','dataset',snap)).rejects.toThrow('METER_VERIFY_FAILED');
    await expect(syncMeter({} as Firestore,'owner','other-dataset',snap)).rejects.toThrow('METER_DATASET_CHANGED');
  });
});
