// 신규 과제(v2.0 이후)의 브라우저 관찰 검증 헬퍼. 검증 컨테이너 안에서 /work/browser.mjs로 사용된다.
// 특정 DOM 구조·API·내부 구현을 가정하지 않고 사용자가 실제로 보는 화면과 네트워크만 관찰한다.
import { createRequire } from 'node:module';
import { createServer } from 'node:http';
import { createReadStream, existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { extname, join, resolve } from 'node:path';
import { sh } from './lib.mjs';

const require = createRequire('/opt/pw/');
const { chromium } = require('playwright');
const { PNG } = require('pngjs');

/** 자동으로 확인할 수 없는 항목. 성공이나 실패로 바꾸지 않고 미검증(NOT_RUN)으로 남긴다. */
export class Unverified extends Error {}

/** 객관적으로 판정할 수 있으면 PASSED/FAILED, 근거를 얻지 못하면 NOT_RUN(미검증)으로 기록한다. */
export async function judge(report, id, title, requirementIds, fn) {
  try {
    const detail = await fn();
    report.result.commonChecks.push({ id, title, requirementIds, status: 'PASSED', detail: detail ?? '' });
  } catch (e) {
    const status = e instanceof Unverified ? 'NOT_RUN' : 'FAILED';
    report.result.commonChecks.push({ id, title, requirementIds, status, detail: String(e?.message ?? e).slice(0, 800) });
  }
}

const GL_ARGS = ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--enable-webgl', '--no-sandbox'];
const LOCAL_HOSTS = new Set(['localhost', '127.0.0.1', '[::1]', '::1']);

export async function launch() {
  return chromium.launch({ headless: true, args: GL_ARGS });
}

/** 페이지를 열고 오류·외부 요청·실패한 같은 출처 요청을 수집한다. */
export async function openPage(browser, url, { width = 1280, height = 800, mobile = false } = {}) {
  const context = await browser.newContext({
    viewport: { width, height }, deviceScaleFactor: 1, isMobile: mobile, hasTouch: mobile, serviceWorkers: 'block',
  });
  const page = await context.newPage();
  const seen = { pageErrors: [], consoleErrors: [], external: [], failed: [], requests: [] };
  page.on('pageerror', (e) => seen.pageErrors.push(String(e?.message ?? e).slice(0, 300)));
  page.on('console', (m) => { if (m.type() === 'error') seen.consoleErrors.push(m.text().slice(0, 300)); });
  page.on('request', (r) => {
    const u = new URL(r.url());
    if (u.protocol === 'data:' || u.protocol === 'blob:' || u.protocol === 'about:') return;
    seen.requests.push(r.url());
    if (!LOCAL_HOSTS.has(u.hostname)) seen.external.push(r.url());
  });
  page.on('requestfailed', (r) => {
    const u = new URL(r.url());
    if (u.protocol === 'data:' || u.protocol === 'blob:') return;
    if (/ERR_ABORTED/.test(r.failure()?.errorText ?? '')) return; // 페이지 이동·재시도로 취소된 요청
    seen.failed.push(`요청 실패 ${u.hostname === 'localhost' || u.hostname === '127.0.0.1' ? u.pathname : u.hostname}`);
  });
  page.on('response', (r) => {
    const u = new URL(r.url());
    if (LOCAL_HOSTS.has(u.hostname) && r.status() >= 400) seen.failed.push(`${r.status()} ${u.pathname}`);
  });
  await page.goto(url, { waitUntil: 'load', timeout: 60_000 });
  await page.waitForTimeout(1500);
  return { page, context, seen };
}

export function decode(buffer) {
  return PNG.sync.read(buffer);
}

/** 화면의 색 다양성과 밝기를 계산한다. 빈(단색) 화면 판별에 쓴다. */
export function colorStats(buffer) {
  const { data, width, height } = decode(buffer);
  const buckets = new Map();
  let luma = 0;
  const total = width * height;
  for (let i = 0; i < data.length; i += 4) {
    const key = ((data[i] >> 4) << 8) | ((data[i + 1] >> 4) << 4) | (data[i + 2] >> 4);
    buckets.set(key, (buckets.get(key) ?? 0) + 1);
    luma += 0.2126 * data[i] + 0.7152 * data[i + 1] + 0.0722 * data[i + 2];
  }
  let dominant = 0;
  for (const n of buckets.values()) dominant = Math.max(dominant, n);
  return { distinctColors: buckets.size, dominantRatio: dominant / total, meanLuma: luma / total / 255, width, height };
}

/** 두 화면에서 눈에 띄게 달라진 픽셀 비율(0~1). */
export function diffRatio(a, b) {
  const x = decode(a); const y = decode(b);
  if (x.width !== y.width || x.height !== y.height) return 1;
  let changed = 0;
  for (let i = 0; i < x.data.length; i += 4) {
    if (Math.abs(x.data[i] - y.data[i]) + Math.abs(x.data[i + 1] - y.data[i + 1]) + Math.abs(x.data[i + 2] - y.data[i + 2]) > 48) changed++;
  }
  return changed / (x.width * x.height);
}

export const shot = (page, options = {}) => page.screenshot({ type: 'png', ...options });

/** 화면에 보이는 모든 텍스트(페이지를 끝까지 스크롤하며 누적)를 모은다. */
export async function visibleText(page, steps = 8) {
  const parts = new Set();
  const height = await page.evaluate(() => document.documentElement.scrollHeight);
  const viewport = page.viewportSize()?.height ?? 800;
  for (let i = 0; i <= steps; i++) {
    await page.evaluate((y) => window.scrollTo(0, y), Math.round(((height - viewport) * i) / steps));
    await page.waitForTimeout(300);
    parts.add(await page.evaluate(() => document.body.innerText));
  }
  await page.evaluate(() => window.scrollTo(0, 0));
  return [...parts].join('\n');
}

/** 접근 가능한 이름이 패턴과 맞는 첫 번째 보이는 버튼·링크·탭을 누른다. 없으면 false. */
export async function clickNamed(page, pattern) {
  for (const role of ['button', 'tab', 'link', 'menuitem', 'switch', 'checkbox']) {
    const loc = page.getByRole(role, { name: pattern }).first();
    if (await loc.count() && await loc.isVisible().catch(() => false)) {
      // 클릭에 실패하면 눌렀다고 보고하지 않는다(눌리지 않은 컨트롤로 화면 변화를 판정하지 않기 위해).
      try { await loc.click({ timeout: 5000 }); } catch { return false; }
      return true;
    }
  }
  return false;
}

/** 텍스트 파일(소스 문서)에서 패턴을 찾는다. assets/·node_modules·빌드 산출물은 제외한다. */
export function sourceMentions(root, pattern, { skip = ['node_modules', 'target', 'dist', 'build', '.git', 'assets', 'static'], exts = ['.md', '.txt', '.tsx', '.ts', '.jsx', '.js', '.html', '.json', '.java'] } = {}) {
  const hits = [];
  const walk = (dir) => {
    if (!existsSync(dir)) return;
    for (const name of readdirSync(dir)) {
      if (skip.includes(name)) continue;
      const full = join(dir, name);
      const st = statSync(full);
      if (st.isDirectory()) walk(full);
      else if (exts.some((e) => name.toLowerCase().endsWith(e)) && st.size < 400_000 && pattern.test(readFileSync(full, 'utf8'))) hits.push(full.slice(root.length + 1));
    }
  };
  walk(root);
  return hits;
}

// ---- PostgreSQL(검증 컨테이너 안의 로컬 서버) ----
const PGDATA = '/tmp/pgdata';
// sh()는 로그인 셸(bash -l)이라 이미지의 PATH가 초기화되므로 PostgreSQL 실행 파일은 절대 경로로 부른다.
const PGBIN = '/usr/lib/postgresql/17/bin';
export async function startPostgres({ db, user, password }) {
  await sh(`rm -rf ${PGDATA} && install -d -o postgres -g postgres ${PGDATA}`, { cwd: '/' });
  const init = await sh(`gosu postgres ${PGBIN}/initdb -D ${PGDATA} -A trust --encoding=UTF8`, { cwd: '/' });
  if (init.code !== 0) throw new Error(`initdb 실패: ${init.out.slice(-300)}`);
  const start = await sh(`gosu postgres ${PGBIN}/pg_ctl -D ${PGDATA} -o "-c listen_addresses=127.0.0.1 -c port=5432" -l /tmp/pg.log -w start`, { cwd: '/' });
  if (start.code !== 0) throw new Error(`PostgreSQL 시작 실패: ${start.out.slice(-300)}`);
  await sh(`${PGBIN}/psql -h 127.0.0.1 -U postgres -c "create user ${user} with password '${password}'" -c "create database ${db} owner ${user}"`, { cwd: '/' });
}

export async function psql(db, sql) {
  const r = await sh(`${PGBIN}/psql -h 127.0.0.1 -U postgres -d ${db} -At -F '|' -c "${sql.replaceAll('"', '\\"')}"`, { cwd: '/' });
  if (r.code !== 0) throw new Error(`psql 실패: ${r.out.slice(-200)}`);
  return r.out.trim();
}

/** 앱이 만든 사용자 테이블의 행 수 합계(Flyway·Liquibase 이력 테이블 제외). */
export async function userTableRows(db) {
  const tables = (await psql(db, "select tablename from pg_tables where schemaname='public' and tablename not in ('flyway_schema_history','databasechangelog','databasechangeloglock')")).split('\n').filter(Boolean);
  let rows = 0;
  // 제출물이 만든 테이블 이름이 셸 명령에 들어가므로 안전한 식별자만 조회한다.
  for (const t of tables.filter((n) => /^[A-Za-z0-9_]+$/.test(n))) rows += Number(await psql(db, `select count(*) from "${t}"`));
  return { tables, rows };
}

// ---- 결과물 실행 ----
import { mkdirSync } from 'node:fs';
import { background, waitForHttp } from './lib.mjs';

/** jar를 독립 디렉터리에서 실행하고 `/`가 응답할 때까지 기다린다. 특정 API 경로(health 등)를 가정하지 않는다. */
export async function startJarAt(jar, runDir, { port = 8080, timeoutMs = 150_000 } = {}) {
  mkdirSync(runDir, { recursive: true });
  const proc = background(`java -jar ${jar} --server.port=${port}`, { cwd: runDir });
  const ok = await waitForHttp(`http://127.0.0.1:${port}/`, timeoutMs);
  return { proc, ok };
}

/** 화면에서 가장 큰 캔버스의 위치·크기. 없으면 null. */
export async function largestCanvas(page) {
  const handles = await page.locator('canvas').elementHandles();
  let best = null;
  for (const h of handles) {
    const box = await h.boundingBox();
    if (box && box.width >= 100 && box.height >= 100 && (!best || box.width * box.height > best.width * best.height)) best = box;
  }
  return best;
}

/** 아무 입력도 없을 때 화면이 스스로 바뀌는 정도(애니메이션 기준선). 입력 반응 판정은 이 값을 넘어야 한다. */
export async function idleDrift(page, box, waitMs = 600) {
  const a = await clipShot(page, box);
  await page.waitForTimeout(waitMs);
  return diffRatio(a, await clipShot(page, box));
}

/** 빌드 결과(dist)를 정적으로 제공한다. 확장자가 있는 파일이 없으면 404를 돌려주고(누락된 에셋을 숨기지 않음) 확장자가 없는 경로만 index.html로 대체한다. */
export function serveDist(root, port) {
  const types = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.png': 'image/png', '.jpg': 'image/jpeg', '.svg': 'image/svg+xml', '.ttf': 'font/ttf', '.woff2': 'font/woff2', '.wasm': 'application/wasm' };
  const base = resolve(root);
  const server = createServer((req, res) => {
    const path = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    let file = resolve(base, `.${path}`);
    if (!file.startsWith(base)) { res.writeHead(403).end(); return; }
    if (!existsSync(file) || statSync(file).isDirectory()) {
      if (extname(path)) { res.writeHead(404).end(); return; }
      file = join(base, 'index.html');
    }
    if (!existsSync(file)) { res.writeHead(404).end(); return; }
    res.writeHead(200, { 'content-type': types[extname(file)] ?? 'application/octet-stream' });
    createReadStream(file).pipe(res);
  });
  return new Promise((r) => server.listen(port, '127.0.0.1', () => r(server)));
}

export const clipShot = (page, box) => page.screenshot({ type: 'png', clip: { x: box.x, y: box.y, width: Math.min(box.width, 1280), height: Math.min(box.height, 800) } });
