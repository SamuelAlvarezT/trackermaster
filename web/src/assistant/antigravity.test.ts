import { describe, expect, it, vi } from 'vitest';
import { auditFacts, auditRequest, parseAudit, runAntigravity, syntheticFacts, TOKEN_LIMIT } from '../../agent/antigravity.ts';
import { productionGeminiOptions } from '../../agent/intelligence.ts';
import type { Report } from './engine.ts';

const response=(body:unknown,status=200)=>new Response(JSON.stringify(body),{status});
const answer={status:'completed',output_text:JSON.stringify({findings:['tasks_gap','habit_gap','focus_gap'],priorities:['focus_gap','tasks_gap','habit_gap']})};
const pause=async()=>{};
describe('bounded Antigravity audit',()=>{
  it('requests only the unavailable function and finite token target',()=>{
    const r=auditRequest(syntheticFacts);
    expect(r.tools.map(t=>t.type)).toEqual(['function']);
    expect(r.agent_config.max_total_tokens).toBe(TOKEN_LIMIT);
    expect(r.background).toBe(true);
  });
  it('allows only a permutation of locally verified codes',()=>{
    expect(parseAudit(answer,syntheticFacts)).toMatch(/^Planificar/);
    expect(()=>parseAudit({...answer,output_text:'{"findings":["tasks_gap"],"priorities":["tasks_gap"]}'},syntheticFacts)).toThrow();
    expect(()=>parseAudit({...answer,steps:[{type:'function_call'}]},syntheticFacts)).toThrow();
  });
  it('excludes all private data and rejects incomplete tasks',()=>{
    const r={cadence:'weekly',phase:'final',coverage:'complete',metrics:{tasks:{planned:5,completed:3,missed:2,unknown:0},focusSeconds:0,money:{private:'SECRET'}},evidence:[{completed:1,eligible:3,unknown:0,title:'SECRET'}],summary:'SECRET'} as unknown as Report;
    expect(auditFacts(r)).toEqual(syntheticFacts);
    expect(JSON.stringify(auditRequest(auditFacts(r)!))).not.toContain('SECRET');
    r.metrics.tasks.unknown=1;
    expect(auditFacts(r)).toBeUndefined();
  });
  it('requires explicit independent production consent',()=>{
    expect(productionGeminiOptions({allowGeminiReports:true}).analyst).toBe(false);
    expect(productionGeminiOptions({allowAntigravityAudit:true}).analyst).toBe(false);
    expect(productionGeminiOptions({allowGeminiReports:true,allowAntigravityAudit:true}).analyst).toBe(true);
  });
  it('polls one interaction, never creates a second one',async()=>{
    const request=vi.fn().mockResolvedValueOnce(response({id:'test_1',status:'in_progress'})).mockResolvedValueOnce(response(answer));
    const result=await runAntigravity('test',auditRequest(syntheticFacts),{request,pause});
    expect(result.status).toBe('ok');
    expect(request.mock.calls.map(c=>c[1].method)).toEqual(['POST','GET']);
  });
  it('cancels requires_action without continuing or executing a function',async()=>{
    const request=vi.fn().mockResolvedValueOnce(response({id:'test_2',status:'requires_action'})).mockResolvedValueOnce(response({status:'cancelled'}));
    const result=await runAntigravity('test',auditRequest(syntheticFacts),{request,pause});
    expect(result).toMatchObject({status:'invalid',cancelled:true,unconfirmed:false});
    expect(request.mock.calls[1][0]).toMatch(/:cancel$/);
    expect(request).toHaveBeenCalledTimes(2);
  });
  it('never retries an ambiguous initial timeout or 429',async()=>{
    const timeout=vi.fn().mockRejectedValue(new DOMException('timeout','TimeoutError'));
    expect(await runAntigravity('test',auditRequest(syntheticFacts),{request:timeout,pause})).toMatchObject({unconfirmed:true,status:'network:timeout'});
    expect(timeout).toHaveBeenCalledTimes(1);
    const limited=vi.fn().mockResolvedValue(response({},429));
    expect((await runAntigravity('test',auditRequest(syntheticFacts),{request:limited,pause})).status).toBe('HTTP 429');
    expect(limited).toHaveBeenCalledTimes(1);
  });
  it('cancels after the polling bound',async()=>{
    const request=vi.fn().mockImplementation(async()=>response({id:'test_3',status:'in_progress'}));
    const result=await runAntigravity('test',auditRequest(syntheticFacts),{request,pause});
    expect(result).toMatchObject({polls:8,status:'network:timeout',unconfirmed:true});
    expect(request).toHaveBeenCalledTimes(10);
  });
});
