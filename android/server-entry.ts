import fs from 'node:fs';
import path from 'node:path';
import { startServer, ensureSessionToken } from '../desktop/src/server-host.js';

async function boot() {
  const dataDir = process.env.FREEAPI_DATA_DIR || path.resolve(process.cwd(), 'data');
  const clientDist = process.env.CLIENT_DIST || path.resolve(process.cwd(), 'client-dist');
  const host = process.env.HOST || '127.0.0.1';
  const preferredPort = Number(process.env.PORT || '3001') || 3001;

  fs.mkdirSync(dataDir, { recursive: true });
  const dbPath = process.env.FREEAPI_DB_PATH || path.join(dataDir, 'freeapi.db');

  const { port } = await startServer({
    dbPath,
    clientDist,
    host,
    preferredPort,
  });

  const token = ensureSessionToken();
  process.stdout.write(`FREELLMAPI_READY:${port}:${token}\n`);
}

boot().catch((err) => {
  console.error('[android-server] Fatal boot error:', err);
  process.exit(1);
});
