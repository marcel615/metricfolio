import { createServer } from 'node:http';
import { mkdirSync, readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';
import { canonicalJSON, compare, InputError, validate } from './report.mjs';

const host = '127.0.0.1';
const port = Number(process.env.METRICFOLIO_PORT ?? 4732);
const dbPath = resolve(process.env.METRICFOLIO_DB ?? fileURLToPath(new URL('data/metricfolio.sqlite', import.meta.url)));
const assets = new Map([
  ['/', ['public/index.html', 'text/html']],
  ['/app.js', ['public/app.js', 'text/javascript']],
  ['/charts.js', ['public/charts.js', 'text/javascript']],
  ['/style.css', ['public/style.css', 'text/css']],
  ['/agent', ['AGENTS.md', 'text/plain']],
  ['/api/v1/example', ['examples/example.json', 'application/json']]
]);
const reports = '/api/v1/reports';

mkdirSync(dirname(dbPath), { recursive: true });
const db = new DatabaseSync(dbPath);
db.exec(`
  PRAGMA busy_timeout = 3000;
  CREATE TABLE IF NOT EXISTS reports (
    id TEXT PRIMARY KEY NOT NULL, series TEXT NOT NULL, title TEXT NOT NULL,
    created_at TEXT NOT NULL, payload TEXT NOT NULL CHECK (json_valid(payload))
  ) STRICT;
`);
const list = db.prepare('SELECT id, series, title, created_at AS createdAt FROM reports ORDER BY created_at DESC, id');
const find = db.prepare('SELECT payload, created_at AS createdAt FROM reports WHERE id = ?');
const insert = db.prepare('INSERT INTO reports VALUES (?, ?, ?, ?, ?) ON CONFLICT(id) DO NOTHING');

function load(id) {
  const row = find.get(id);
  if (!row) throw new InputError(404, '보고서를 찾을 수 없습니다.');
  return { ...JSON.parse(row.payload), createdAt: row.createdAt };
}

function json(response, status, value) {
  response.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
  response.end(JSON.stringify(value));
}

async function readReport(request) {
  if (request.headers['content-type']?.split(';')[0].trim().toLowerCase() !== 'application/json') {
    throw new InputError(415, 'Content-Type must be application/json');
  }
  const maxBytes = 2 * 1024 * 1024;
  const chunks = [];
  let size = 0;
  for await (const chunk of request.iterator({ destroyOnReturn: false })) {
    size += chunk.length;
    if (size > maxBytes) {
      request.resume();
      throw new InputError(413, 'Report exceeds 2 MiB');
    }
    chunks.push(chunk);
  }
  try {
    return JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(Buffer.concat(chunks)));
  } catch {
    throw new InputError(400, 'Expected valid UTF-8 JSON');
  }
}

const server = createServer(async (request, response) => {
  const address = `${host}:${server.address().port}`;
  const origin = `http://${address}`;
  response.setHeader('Cache-Control', 'no-store');
  response.setHeader('X-Content-Type-Options', 'nosniff');
  response.setHeader('Content-Security-Policy',
    "default-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'");
  try {
    if (request.headers.host !== address || (request.headers.origin && request.headers.origin !== origin)) {
      throw new InputError(403, 'Use the local Metricfolio URL.');
    }
    const url = new URL(request.url, origin);
    const path = url.pathname;
    const method = request.method;
    if (method === 'GET' && path === '/favicon.ico') {
      response.writeHead(204);
      return response.end();
    }
    if (method === 'GET' && assets.has(path)) {
      const [file, type] = assets.get(path);
      const body = readFileSync(new URL(file, import.meta.url));
      response.writeHead(200, { 'Content-Type': `${type}; charset=utf-8` });
      return response.end(body);
    }
    if (method === 'GET' && path === reports) return json(response, 200, list.all());
    if (method === 'POST' && path === reports) {
      const report = await readReport(request);
      validate(report);
      const payload = canonicalJSON(report);
      const { changes } = insert.run(report.id, report.series, report.title, new Date().toISOString(), payload);
      if (!changes && find.get(report.id).payload !== payload) {
        throw new InputError(409, 'This report ID already exists. Use a new ID for a new snapshot.');
      }
      response.setHeader('Location', `${reports}/${report.id}`);
      return json(response, changes ? 201 : 200, { id: report.id, url: `${origin}/?report=${report.id}` });
    }
    const detail = /^\/api\/v1\/reports\/([a-z0-9-]+)$/.exec(path);
    if (method === 'GET' && detail) return json(response, 200, load(detail[1]));
    if (method === 'GET' && path === '/api/v1/compare') {
      const baseline = load(url.searchParams.get('baseline'));
      const target = load(url.searchParams.get('target'));
      if (baseline.id === target.id || baseline.series !== target.series) {
        throw new InputError(400, '같은 분석 그룹에서 서로 다른 보고서를 선택하세요.');
      }
      return json(response, 200, { baseline: baseline.title, target: target.title, metrics: compare(baseline, target) });
    }
    throw new InputError(404, '경로를 찾을 수 없습니다.');
  } catch (error) {
    if (!(error instanceof InputError)) console.error(error);
    json(response, error.status ?? 500, { error: error.status ? error.message : '서버 오류가 발생했습니다.' });
  }
});
server.listen(port, host, () => console.log(`Metricfolio · http://${host}:${server.address().port}/`));
