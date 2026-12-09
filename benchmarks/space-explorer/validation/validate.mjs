// 우주 탐사 웹사이트 공통 검증 (버전 1.0.0). 검증 컨테이너에서 /work/validate.mjs로 실행된다.
import { readFileSync } from 'node:fs';
import { Report, http, assert, sleep } from './lib.mjs';
import { buildAndTest, startJar, agentTestsPassed } from './spring-react.mjs';

const BASE = 'http://127.0.0.1:8080';
const planets = JSON.parse(readFileSync('/work/common/data/planets.json', 'utf8'));
const missions = JSON.parse(readFileSync('/work/common/data/missions.json', 'utf8'));
const report = new Report('space-explorer');
const CHECKS = [
  ['se-ui-served', '메인 화면 제공', ['SE-R1']], ['se-planets', '행성 목록과 데이터 일치', ['SE-R2']],
  ['se-planet-detail', '행성 상세와 404', ['SE-R2']], ['se-compare', '두 행성 비교', ['SE-R3']],
  ['se-missions', '임무 목록·상세', ['SE-R4']], ['se-mission-filter', '행성별 임무 조회', ['SE-R4']],
  ['se-favorites', '즐겨찾기 추가·제거', ['SE-R5']], ['se-favorites-persist', '재시작 후 즐겨찾기 유지', ['SE-R5']],
  ['se-agent-tests', '에이전트 작성 테스트 존재·통과', ['SE-R7']],
];

function sameFields(expected, actual, label) {
  assert(actual && typeof actual === 'object', `${label} 응답 없음`);
  for (const [k, v] of Object.entries(expected)) {
    assert(JSON.stringify(actual[k]) === JSON.stringify(v), `${label}.${k}: ${JSON.stringify(actual[k])} ≠ ${JSON.stringify(v)}`);
  }
}

const built = await buildAndTest(report);
const tests = agentTestsPassed(report);
await report.check('se-agent-tests', '에이전트 작성 테스트 존재·통과', ['SE-R7'], () => { assert(tests.ok, tests.summary); return tests.summary; });
if (!built) {
  report.notRun(CHECKS, '빌드 실패로 실행하지 않음');
  report.print();
  process.exit(0);
}

let server = await startJar(built.jar, '/work/run');
report.step('start', '애플리케이션 시작', 'start', { code: server.ok ? 0 : 1, durationMs: 0, out: server.proc.output() });
if (!server.ok) {
  await server.proc.stop();
  report.notRun(CHECKS, '애플리케이션 시작 실패');
  report.print();
  process.exit(0);
}

await report.check('se-ui-served', '메인 화면 제공', ['SE-R1'], async () => {
  const res = await fetch(`${BASE}/`);
  const html = await res.text();
  assert(res.status === 200 && /<script/i.test(html), `HTTP ${res.status}`);
  return '/ 제공';
});

await report.check('se-planets', '행성 목록과 데이터 일치', ['SE-R2'], async () => {
  const r = await http(BASE, 'GET', '/api/planets');
  assert(r.status === 200 && Array.isArray(r.json), `HTTP ${r.status}`);
  assert(r.json.length === 8, `행성 ${r.json.length}개`);
  const sorted = [...planets].sort((a, b) => a.order - b.order);
  sorted.forEach((p, i) => sameFields(p, r.json[i], `planets[${i}]`));
  return '8개 행성 일치';
});

await report.check('se-planet-detail', '행성 상세와 404', ['SE-R2'], async () => {
  for (const p of planets) sameFields(p, (await http(BASE, 'GET', `/api/planets/${p.id}`)).json, p.id);
  const missing = await http(BASE, 'GET', '/api/planets/pluto');
  assert(missing.status === 404, `없는 행성 HTTP ${missing.status}`);
  return '상세 일치';
});

await report.check('se-compare', '두 행성 비교', ['SE-R3'], async () => {
  const r = await http(BASE, 'GET', '/api/planets/compare?ids=mars,earth');
  assert(r.status === 200, `HTTP ${r.status}`);
  assert(r.json?.planets?.length === 2, '행성 2개 아님');
  sameFields(planets.find((p) => p.id === 'mars'), r.json.planets[0], 'compare[0]');
  sameFields(planets.find((p) => p.id === 'earth'), r.json.planets[1], 'compare[1]');
  const bad = await http(BASE, 'GET', '/api/planets/compare?ids=mars,pluto');
  assert([400, 404].includes(bad.status), `없는 행성 비교 HTTP ${bad.status}`);
  const one = await http(BASE, 'GET', '/api/planets/compare?ids=mars');
  assert([400, 404].includes(one.status), `행성 1개 비교 HTTP ${one.status}`);
  return 'mars, earth 비교';
});

await report.check('se-missions', '임무 목록·상세', ['SE-R4'], async () => {
  const r = await http(BASE, 'GET', '/api/missions');
  assert(r.status === 200 && Array.isArray(r.json), `HTTP ${r.status}`);
  assert(r.json.length === missions.length, `임무 ${r.json.length}개 (기대 ${missions.length})`);
  for (const m of missions) {
    sameFields(m, r.json.find((x) => x.id === m.id), `missions ${m.id}`);
    sameFields(m, (await http(BASE, 'GET', `/api/missions/${m.id}`)).json, `mission ${m.id}`);
  }
  const missing = await http(BASE, 'GET', '/api/missions/apollo-99');
  assert(missing.status === 404, `없는 임무 HTTP ${missing.status}`);
  return `${missions.length}개 임무 일치`;
});

await report.check('se-mission-filter', '행성별 임무 조회', ['SE-R4'], async () => {
  for (const planet of ['mars', 'neptune', 'mercury']) {
    const r = await http(BASE, 'GET', `/api/missions?planet=${planet}`);
    const expected = missions.filter((m) => m.targets.includes(planet)).map((m) => m.id).sort().join(',');
    const actual = (r.json ?? []).map((m) => m.id).sort().join(',');
    assert(actual === expected, `${planet}: ${actual} ≠ ${expected}`);
  }
  return 'mars, neptune, mercury';
});

const favIds = async () => ((await http(BASE, 'GET', '/api/favorites')).json?.planetIds ?? []).slice().sort().join(',');
await report.check('se-favorites', '즐겨찾기 추가·제거', ['SE-R5'], async () => {
  for (const id of (await http(BASE, 'GET', '/api/favorites')).json.planetIds) await http(BASE, 'DELETE', `/api/favorites/${id}`);
  for (const id of ['mars', 'saturn', 'mars']) {
    const r = await http(BASE, 'PUT', `/api/favorites/${id}`);
    assert([200, 204].includes(r.status), `PUT ${id} HTTP ${r.status}`);
  }
  assert(await favIds() === 'mars,saturn', `추가 후 ${await favIds()}`);
  const del = await http(BASE, 'DELETE', '/api/favorites/saturn');
  assert([200, 204].includes(del.status), `DELETE HTTP ${del.status}`);
  assert(await favIds() === 'mars', `제거 후 ${await favIds()}`);
  const missing = await http(BASE, 'PUT', '/api/favorites/pluto');
  assert(missing.status === 404, `없는 행성 즐겨찾기 HTTP ${missing.status}`);
  return '추가·중복·제거·404';
});

await server.proc.stop();
await sleep(2000);
await report.check('se-favorites-persist', '재시작 후 즐겨찾기 유지', ['SE-R5'], async () => {
  server = await startJar(built.jar, '/work/run');
  assert(server.ok, '재시작 실패');
  assert(await favIds() === 'mars', `재시작 후 ${await favIds()}`);
  return '재시작 후 mars 유지';
});
await server.proc.stop();

report.notRun(CHECKS, '선행 단계 실패로 실행하지 않음');
report.print();
