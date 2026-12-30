/** Shape guard only; actual acceptance is checked against Google's API. */
export const plausibleGeminiKey = (key: unknown): key is string =>
  typeof key === 'string' && /^[A-Za-z0-9._-]{20,512}$/.test(key);

const transportCodes = new Set([
  'EACCES', 'EPERM', 'ENOTFOUND', 'EAI_AGAIN', 'ECONNREFUSED', 'ECONNRESET',
  'ENETUNREACH', 'EHOSTUNREACH', 'ETIMEDOUT', 'UND_ERR_CONNECT_TIMEOUT',
  'UND_ERR_HEADERS_TIMEOUT', 'UND_ERR_BODY_TIMEOUT', 'UND_ERR_SOCKET',
  'CERT_HAS_EXPIRED', 'UNABLE_TO_VERIFY_LEAF_SIGNATURE', 'SELF_SIGNED_CERT_IN_CHAIN',
  'DEPTH_ZERO_SELF_SIGNED_CERT', 'ERR_TLS_CERT_ALTNAME_INVALID', 'ERR_INVALID_CHAR',
  'ERR_INVALID_HTTP_TOKEN', 'ABORT_ERR', 'ERR_TLS_HANDSHAKE_TIMEOUT'
]);
export function networkStatus(error: unknown): string {
  const e=error as {name?:string;code?:string;cause?:{code?:string}};
  for(const code of [e?.cause?.code,e?.code]) if(code && transportCodes.has(code)) return 'network:'+code;
  if(e?.name==='TimeoutError'||e?.name==='AbortError') return 'network:timeout';
  return 'network:unknown';
}

const authReasons = new Set(['API_KEY_INVALID','API_KEY_SERVICE_BLOCKED','API_KEY_HTTP_REFERRER_BLOCKED',
  'API_KEY_IP_ADDRESS_BLOCKED','API_KEY_ANDROID_APP_BLOCKED','API_KEY_IOS_APP_BLOCKED',
  'ACCESS_TOKEN_TYPE_UNSUPPORTED','SERVICE_DISABLED','PERMISSION_DENIED','UNAUTHENTICATED',
  'RESOURCE_EXHAUSTED','INVALID_ARGUMENT','FAILED_PRECONDITION']);
export async function safeHttpStatus(res: Response): Promise<string> {
  const status = 'HTTP '+res.status;
  try {
    const body=await res.json() as {error?:{status?:string;details?:{reason?:string}[]}};
    const reason=body.error?.details?.map(d=>d.reason).find(r=>r && authReasons.has(r)) ?? body.error?.status;
    return reason && authReasons.has(reason) ? `${status}:${reason}` : status;
  } catch { return status; }
}

/** Read-only model metadata request: no prompts, personal data, or generation tokens. */
export async function geminiPreflight(key: unknown) {
  if(!key) return {status:'missing-key',ms:0};
  if(!plausibleGeminiKey(key)) return {status:'invalid-key-format',ms:0};
  const start=Date.now();
  try {
    const res=await fetch('https://generativelanguage.googleapis.com/v1beta/models?pageSize=1',{
      method:'GET',redirect:'error',headers:{'x-goog-api-key':key},signal:AbortSignal.timeout(15000)
    });
    if(!res.ok) return {status:await safeHttpStatus(res),ms:Date.now()-start};
    const body=await res.json() as {models?:unknown};
    return {status:Array.isArray(body.models)?'ok':'invalid-response',ms:Date.now()-start};
  } catch(e) { return {status:networkStatus(e),ms:Date.now()-start}; }
}
