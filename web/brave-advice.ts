import { execFile } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import type { IncomingMessage } from 'node:http';
import type { Plugin } from 'vite';
import { BRAVE_ADVICE_MAX_BYTES, BRAVE_ADVICE_PATH, readBraveAdviceContext, type BraveAdviceResult } from './src/digital-context/brave-advice.ts';

const hostnames = ['localhost:5173', '127.0.0.1:5173'];
const loopback = ['127.0.0.1', '::1', '::ffff:127.0.0.1'];
const cwd = fileURLToPath(new URL('./', import.meta.url));

async function readBody(request: IncomingMessage) {
  let size = 0;
  const chunks: Buffer[] = [];
  for await (const chunk of request.iterator({ destroyOnReturn: false }) as AsyncIterable<Buffer>) {
    size += chunk.length;
    if (size > BRAVE_ADVICE_MAX_BYTES) {
      request.resume();
      return;
    }
    chunks.push(chunk);
  }
  return Buffer.concat(chunks).toString('utf8');
}

function runAgent(context: ReturnType<typeof readBraveAdviceContext>): Promise<BraveAdviceResult> {
  return new Promise(resolve => {
    const child = execFile(process.execPath, ['--experimental-strip-types', 'agent/cli.ts', 'brave-advice'], {
      cwd, encoding: 'utf8', windowsHide: true, timeout: 65000, maxBuffer: 24000,
    }, (error, stdout) => {
      if (!error) {
        try { resolve(JSON.parse(stdout) as BraveAdviceResult); return; } catch { /* invalid agent response */ }
      }
      resolve({ status: 'unavailable' });
    });
    child.stdin?.on('error', () => {});
    child.stdin?.end(JSON.stringify(context));
  });
}

export function braveAdvice(): Plugin {
  return {
    name: 'trackmaster-brave-advice',
    configureServer(server) {
      server.middlewares.use(async (request, response, next) => {
        if (request.url !== BRAVE_ADVICE_PATH) return next();
        const host = request.headers.host ?? '';
        if (!hostnames.includes(host) || !loopback.includes(request.socket.remoteAddress ?? '') ||
            request.headers.origin !== `http://${host}` || request.headers['sec-fetch-site'] !== 'same-origin') {
          response.writeHead(403).end();
          return;
        }
        if (request.method !== 'POST' || request.headers['content-type']?.split(';')[0] !== 'application/json') {
          response.writeHead(405).end();
          return;
        }

        let context: ReturnType<typeof readBraveAdviceContext>;
        try {
          const body = await readBody(request);
          if (body === undefined) { response.writeHead(413).end(); return; }
          context = readBraveAdviceContext(JSON.parse(body));
        } catch {
          response.writeHead(400).end();
          return;
        }
        const result = await runAgent(context);
        response.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
        response.end(JSON.stringify(result));
      });
    },
  };
}
