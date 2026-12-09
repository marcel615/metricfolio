// Metricfolio 공통 검증 실행 라이브러리. 검증 컨테이너 안에서 /work/lib.mjs로 사용된다.
// 결과는 표준 출력의 `MF_VALIDATION_RESULT <json>` 한 줄로 플랫폼에 전달한다.
import { spawn } from 'node:child_process';
import { existsSync, readFileSync, readdirSync, statSync, createReadStream } from 'node:fs';
import { createServer } from 'node:http';
import { join, extname, resolve } from 'node:path';

const TAIL = 4000;

export function sh(cmd, { cwd = '/work/src', timeoutMs = 15 * 60_000, env = {} } = {}) {
  const started = Date.now();
  return new Promise((done) => {
    const child = spawn('bash', ['-lc', cmd], { cwd, env: { ...process.env, CI: 'true', ...env } });
    let out = '';
    const take = (chunk) => { out = (out + chunk.toString()).slice(-TAIL * 4); };
    child.stdout.on('data', take);
    child.stderr.on('data', take);
    const timer = setTimeout(() => { out += '\n[metricfolio] timeout'; child.kill('SIGKILL'); }, timeoutMs);
    child.on('close', (code) => {
      clearTimeout(timer);
      done({ code: code ?? -1, out: out.slice(-TAIL), durationMs: Date.now() - started });
    });
  });
}

export function background(cmd, { cwd = '/work/src', env = {} } = {}) {
  const child = spawn('bash', ['-lc', `exec ${cmd}`], { cwd, env: { ...process.env, ...env }, detached: true });
  let out = '';
  const take = (chunk) => { out = (out + chunk.toString()).slice(-TAIL); };
  child.stdout.on('data', take);
  child.stderr.on('data', take);
  const exited = new Promise((resolve) => child.on('exit', resolve));
  const kill = (signal) => { try { process.kill(-child.pid, signal); } catch { /* already stopped */ } };
  return {
    output: () => out,
    /** 정상 종료(SIGTERM)를 요청하고 기다린 뒤, 응답이 없을 때만 강제 종료한다. 재시작 검증에서 정상 종료 시 저장되는 데이터를 보존한다. */
    stop: async (graceMs = 20_000) => {
      kill('SIGTERM');
      const done = await Promise.race([exited.then(() => true), new Promise((r) => setTimeout(() => r(false), graceMs))]);
      if (!done) {
        kill('SIGKILL');
        await exited;
      }
    },
  };
}

export async function waitForHttp(url, timeoutMs = 120_000) {
  const until = Date.now() + timeoutMs;
  while (Date.now() < until) {
    try {
      const res = await fetch(url);
      if (res.status < 500) return true;
    } catch { /* not ready */ }
    await new Promise((r) => setTimeout(r, 1000));
  }
  return false;
}

export function npmInstallCommand(dir) {
  return existsSync(join(dir, 'package-lock.json')) ? 'npm ci --no-audit --no-fund' : 'npm install --no-audit --no-fund';
}

export function hasTestScript(dir) {
  try {
    return Boolean(JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8')).scripts?.test);
  } catch { return false; }
}

/** Surefire XML 보고서에서 테스트 수를 집계한다. */
export function parseSurefire(dir) {
  if (!existsSync(dir)) return null;
  const totals = { total: 0, failed: 0, skipped: 0 };
  for (const name of readdirSync(dir).filter((n) => n.startsWith('TEST-') && n.endsWith('.xml'))) {
    const head = readFileSync(join(dir, name), 'utf8').match(/<testsuite[^>]*>/)?.[0] ?? '';
    const attr = (key) => Number(head.match(new RegExp(`\\s${key}="(\\d+)"`))?.[1] ?? 0);
    totals.total += attr('tests');
    totals.failed += attr('failures') + attr('errors');
    totals.skipped += attr('skipped');
  }
  return { ...totals, passed: totals.total - totals.failed - totals.skipped };
}

/** JaCoCo CSV에서 라인 커버리지를 계산한다. */
export function parseJacocoCsv(file) {
  if (!existsSync(file)) return null;
  const rows = readFileSync(file, 'utf8').trim().split('\n').slice(1).map((l) => l.split(','));
  let missed = 0; let covered = 0;
  for (const r of rows) { missed += Number(r[7]); covered += Number(r[8]); }
  const total = missed + covered;
  return { covered, total, linePct: total === 0 ? null : Math.round((covered / total) * 1000) / 10 };
}

/** Vitest JSON 리포터 결과를 집계한다. */
export function parseVitestJson(file) {
  if (!existsSync(file)) return null;
  const j = JSON.parse(readFileSync(file, 'utf8'));
  const tests = (j.testResults ?? []).flatMap((s) => s.assertionResults ?? []);
  return {
    total: j.numTotalTests ?? tests.length,
    passed: j.numPassedTests ?? tests.filter((t) => t.status === 'passed').length,
    failed: j.numFailedTests ?? tests.filter((t) => t.status === 'failed').length,
    skipped: (j.numPendingTests ?? 0) + (j.numTodoTests ?? 0),
    tests: tests.map((t) => ({ title: t.title, fullName: t.fullName, status: t.status, failure: (t.failureMessages ?? []).join('\n').slice(0, 600) })),
  };
}

export function parseVitestCoverage(file) {
  if (!existsSync(file)) return null;
  const lines = JSON.parse(readFileSync(file, 'utf8')).total?.lines;
  if (!lines) return null;
  return { covered: lines.covered, total: lines.total, linePct: lines.total === 0 ? null : lines.pct };
}

const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.svg': 'image/svg+xml', '.png': 'image/png' };

/** 정적 빌드 결과를 제공하는 최소 서버. */
export function serveStatic(root, port) {
  const server = createServer((req, res) => {
    const path = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    let file = resolve(root, `.${path}`);
    if (!file.startsWith(resolve(root))) { res.writeHead(403).end(); return; }
    if (!existsSync(file) || statSync(file).isDirectory()) file = join(root, 'index.html');
    if (!existsSync(file)) { res.writeHead(404).end(); return; }
    res.writeHead(200, { 'content-type': TYPES[extname(file)] ?? 'application/octet-stream' });
    createReadStream(file).pipe(res);
  });
  return new Promise((r) => server.listen(port, '127.0.0.1', () => r(server)));
}

export class Report {
  constructor(benchmark) {
    this.result = {
      schema: 'metricfolio.validation.v1', benchmark, steps: [], agentTests: [], coverage: [],
      staticAnalysis: [], commonChecks: [], startedAt: new Date().toISOString(),
    };
  }

  step(id, label, kind, r, status = r.code === 0 ? 'PASSED' : 'FAILED') {
    this.result.steps.push({ id, label, kind, status, exitCode: r.code, durationMs: r.durationMs, outputTail: r.out });
    return status === 'PASSED';
  }

  skip(id, label, kind, reason) {
    this.result.steps.push({ id, label, kind, status: 'SKIPPED', outputTail: reason });
  }

  agentTests(scope, counts, status) {
    this.result.agentTests.push({ scope, status, ...(counts ?? {}) });
  }

  coverage(scope, tool, cov, reason) {
    this.result.coverage.push(cov ? { scope, tool, status: 'MEASURED', ...cov } : { scope, tool, status: 'NOT_MEASURED', reason });
  }

  staticAnalysis(scope, tool, r, reason) {
    if (!r) { this.result.staticAnalysis.push({ scope, tool, status: 'NOT_APPLICABLE', detail: reason }); return; }
    this.result.staticAnalysis.push({ scope, tool, status: r.code === 0 ? 'PASSED' : 'FAILED', detail: r.out.slice(-1500) });
  }

  async check(id, title, requirementIds, fn) {
    try {
      const detail = await fn();
      this.result.commonChecks.push({ id, title, requirementIds, status: 'PASSED', detail: detail ?? '' });
    } catch (e) {
      this.result.commonChecks.push({ id, title, requirementIds, status: 'FAILED', detail: String(e?.message ?? e).slice(0, 800) });
    }
  }

  notRun(checks, reason) {
    for (const [id, title, requirementIds] of checks) {
      if (!this.result.commonChecks.some((c) => c.id === id)) {
        this.result.commonChecks.push({ id, title, requirementIds, status: 'NOT_RUN', detail: reason });
      }
    }
  }

  print() {
    this.result.finishedAt = new Date().toISOString();
    process.stdout.write(`\nMF_VALIDATION_RESULT ${JSON.stringify(this.result)}\n`);
  }
}

export function assert(condition, message) {
  if (!condition) throw new Error(message);
}

export async function http(base, method, path, body) {
  const res = await fetch(base + path, {
    method,
    headers: body === undefined ? {} : { 'content-type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  let json = null;
  try { json = text ? JSON.parse(text) : null; } catch { /* not json */ }
  return { status: res.status, json, text };
}

export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
