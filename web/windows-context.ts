import { spawn, type ChildProcess } from 'node:child_process';
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';
import type { Plugin } from 'vite';

type DayUsage = { idleSeconds: number; apps: Record<string, number> };

export function windowsContext(): Plugin {
  return {
    name: 'trackmaster-windows-context',
    configureServer(server) {
      // Only the dedicated local Windows launcher enables this endpoint.
      if (process.platform !== 'win32' || process.env.TRACKMASTER_WINDOWS_CONTEXT !== '1' || !process.env.LOCALAPPDATA) return;
      const directory = join(process.env.LOCALAPPDATA, 'TrackMaster');
      const filename = join(directory, 'windows-context.json');
      let history: Record<string, DayUsage> = {};
      let worker: ChildProcess | undefined;
      let enabled = false;
      let error = '';

      try {
        const stored = JSON.parse(readFileSync(filename, 'utf8'));
        history = stored.history ?? {};
        enabled = stored.enabled === true;
      }
      catch (failure) {
        if ((failure as NodeJS.ErrnoException).code !== 'ENOENT') error = 'No se pudo leer el historial local de Windows.';
      }

      function save() {
        mkdirSync(directory, { recursive: true });
        writeFileSync(filename + '.tmp', JSON.stringify({ history, enabled }));
        renameSync(filename + '.tmp', filename);
      }

      function start() {
        if (worker) return;
        const child = spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-File',
          fileURLToPath(new URL('./windows-context.ps1', import.meta.url))], { windowsHide: true });
        worker = child;
        let lastSample: number | undefined;
        let previous = '';
        const close = () => {
          if (worker !== child) return;
          worker = undefined;
          error = 'Windows no pudo iniciar o mantener el seguimiento.';
        };
        child.on('error', close);
        child.on('exit', close);
        createInterface({ input: child.stdout }).on('line', line => {
          if (worker !== child) return;
          const now = Date.now();
          const interval = lastSample === undefined ? 0 : Math.round((now - lastSample) / 1000);
          const day = new Date(now).toLocaleDateString('sv-SE');
          const current = line === ':idle' || /^[\p{L}\p{N} ._()+-]{1,100}$/u.test(line) ? line.toLowerCase() : '';
          if (current && current === previous && interval > 0 && interval <= 10) {
            const usage = history[day] ??= { idleSeconds: 0, apps: {} };
            if (current === ':idle') usage.idleSeconds += interval;
            else usage.apps[current] = (Object.hasOwn(usage.apps, current) ? usage.apps[current] : 0) + interval;
            history = Object.fromEntries(Object.entries(history).sort(([a], [b]) => b.localeCompare(a)).slice(0, 32));
            try { save(); } catch { error = 'No se pudo guardar el historial local de Windows.'; }
          }
          lastSample = now;
          previous = current;
        });
        child.stderr.resume();
      }

      function stop() {
        const child = worker;
        worker = undefined;
        child?.kill();
      }

      server.httpServer?.once('listening', () => { if (enabled) start(); });
      server.httpServer?.once('close', stop);
      server.middlewares.use('/__trackmaster/windows-context', (request, response) => {
        const host = request.headers.host;
        if (!['localhost:5173', '127.0.0.1:5173'].includes(host ?? '') ||
            !['127.0.0.1', '::1', '::ffff:127.0.0.1'].includes(request.socket.remoteAddress ?? '') ||
            request.headers['sec-fetch-site'] !== 'same-origin') {
          response.writeHead(403).end();
          return;
        }
        if (request.method === 'POST' && request.headers.origin === `http://${host}` &&
            ['on', 'off'].includes(String(request.headers['x-trackmaster-monitor']))) {
          const previous = enabled;
          enabled = request.headers['x-trackmaster-monitor'] === 'on';
          try {
            save();
            error = '';
            if (enabled) start();
            else stop();
          } catch {
            enabled = previous;
            error = 'No se pudo guardar la preferencia de Windows.';
          }
        } else if (request.method !== 'GET') {
          response.writeHead(405).end();
          return;
        }
        response.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
        response.end(JSON.stringify({ enabled, running: Boolean(worker), history, error }));
      });
    },
  };
}
