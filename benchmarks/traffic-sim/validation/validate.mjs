// 도시 교통 시뮬레이터 공통 검증 (버전 1.0.0). 검증 컨테이너에서 /work/validate.mjs로 실행된다.
import { Report, http, assert, sleep } from './lib.mjs';
import { buildAndTest, startJar, agentTestsPassed } from './spring-react.mjs';

const BASE = 'http://127.0.0.1:8080';
const report = new Report('traffic-sim');
const CHECKS = [
  ['ts-create', '시뮬레이션 생성과 교차로 4개', ['TS-R1']], ['ts-errors', '입력 검증과 404', ['TS-R6']],
  ['ts-spawn', '생성 주기에 따른 차량 생성', ['TS-R1']], ['ts-signal-phase', '신호 주기', ['TS-R2']],
  ['ts-stop-at-red', '적색 신호 정차와 녹색 재출발', ['TS-R1']], ['ts-arrival', '차량 도착', ['TS-R1']],
  ['ts-stats-consistency', '통계와 실제 상태 일치', ['TS-R5']], ['ts-server-state', '서버 측 독립 상태', ['TS-R6']],
  ['ts-config', '설정 변경 반영', ['TS-R3']], ['ts-results', '결과 저장·조회', ['TS-R7']],
  ['ts-run-pause', '실시간 실행과 일시정지', ['TS-R4']], ['ts-reset', '초기화', ['TS-R4']],
  ['ts-ui-served', '프론트엔드 화면 제공', ['TS-R8']], ['ts-results-persist', '재시작 후 결과 유지', ['TS-R7']],
  ['ts-agent-tests', '에이전트 작성 테스트 존재·통과', ['TS-R9']],
];

const built = await buildAndTest(report);
const tests = agentTestsPassed(report);
await report.check('ts-agent-tests', '에이전트 작성 테스트 존재·통과', ['TS-R9'], () => { assert(tests.ok, tests.summary); return tests.summary; });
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

const config = { spawnIntervalTicks: 10, greenTicks: 30, redTicks: 30 };
let sim; let simPath; let stoppedId; let resultId; let savedResult;
const ready = () => assert(simPath, '시뮬레이션 생성(ts-create) 실패로 검증할 수 없음');
const get = async () => { ready(); return (await http(BASE, 'GET', simPath)).json; };
const step = async (ticks) => {
  ready();
  const r = await http(BASE, 'POST', `${simPath}/step`, { ticks });
  assert(r.status === 200, `step HTTP ${r.status}`);
  return r.json;
};
const phase = (s) => s.intersections.map((i) => `${i.eastWest}/${i.northSouth}`);
function consistent(s) {
  const stopped = s.vehicles.filter((v) => v.state === 'STOPPED').length;
  assert(s.stats.active === s.vehicles.length, `active ${s.stats.active} != vehicles ${s.vehicles.length}`);
  assert(s.stats.spawned - s.stats.arrived === s.stats.active, `spawned-arrived ${s.stats.spawned - s.stats.arrived} != active ${s.stats.active}`);
  const expected = s.vehicles.length === 0 ? 0 : stopped / s.vehicles.length;
  assert(Math.abs(s.stats.congestion - expected) < 0.011, `congestion ${s.stats.congestion} != ${expected.toFixed(3)}`);
  assert(s.stats.averageWaitTicks >= 0 && s.vehicles.every((v) => v.waitTicks >= 0), '대기 시간 음수');
}

await report.check('ts-create', '시뮬레이션 생성과 교차로 4개', ['TS-R1'], async () => {
  const r = await http(BASE, 'POST', '/api/simulations', config);
  assert(r.status === 201, `HTTP ${r.status}`);
  sim = r.json;
  simPath = `/api/simulations/${sim.id}`;
  assert(sim.status === 'READY' && sim.tick === 0, `status ${sim.status} tick ${sim.tick}`);
  const pos = sim.intersections.map((i) => `${i.x},${i.y}`).sort().join(' ');
  assert(pos === '1,1 1,2 2,1 2,2', `교차로 좌표 ${pos}`);
  assert(sim.vehicles.length === 0 && sim.stats.spawned === 0, '초기 차량 존재');
  return `id ${sim.id}`;
});

await report.check('ts-errors', '입력 검증과 404', ['TS-R6'], async () => {
  const bad = await http(BASE, 'POST', '/api/simulations', { spawnIntervalTicks: 0, greenTicks: 30, redTicks: 30 });
  assert(bad.status === 400, `잘못된 설정 HTTP ${bad.status}`);
  const missing = await http(BASE, 'GET', '/api/simulations/999999999');
  assert(missing.status === 404, `없는 시뮬레이션 HTTP ${missing.status}`);
  return '400 / 404';
});

await report.check('ts-spawn', '생성 주기에 따른 차량 생성', ['TS-R1'], async () => {
  const s = await step(10);
  assert(s.tick === 10, `tick ${s.tick}`);
  assert(s.stats.spawned === 4, `spawned ${s.stats.spawned}`);
  const dirs = s.vehicles.map((v) => v.direction).sort().join(',');
  assert(dirs === 'EAST,EAST,SOUTH,SOUTH', `방향 ${dirs}`);
  const s2 = await step(9);
  assert(s2.stats.spawned === 4, `tick 19 spawned ${s2.stats.spawned}`);
  await step(1);
  return 'tick 10에 4대';
});

await report.check('ts-signal-phase', '신호 주기', ['TS-R2'], async () => {
  const s20 = await get();
  assert(phase(s20).every((p) => p === 'GREEN/RED'), `tick ${s20.tick}: ${phase(s20)}`);
  const s30 = await step(10);
  assert(phase(s30).every((p) => p === 'RED/GREEN'), `tick 30: ${phase(s30)}`);
  return 'tick 20 동서 GREEN, tick 30 동서 RED';
});

await report.check('ts-stop-at-red', '적색 신호 정차와 녹색 재출발', ['TS-R1'], async () => {
  const s = await step(15);
  const stopped = s.vehicles.filter((v) => v.direction === 'EAST' && v.state === 'STOPPED');
  assert(stopped.length > 0, `tick ${s.tick}에 정차한 동쪽 차량 없음`);
  stoppedId = stopped[0].id;
  const before = stopped[0];
  const later = await step(4);
  const same = later.vehicles.find((v) => v.id === stoppedId);
  assert(same && same.x === before.x && same.y === before.y, '적색 신호 중 정차 차량이 이동함');
  await step(60 - later.tick);
  const moved = await step(10);
  const after = moved.vehicles.find((v) => v.id === stoppedId);
  assert(!after || after.x > before.x, '녹색 전환 후 정차 차량이 출발하지 않음');
  return `차량 ${stoppedId} 정차 후 재출발`;
});

await report.check('ts-arrival', '차량 도착', ['TS-R1'], async () => {
  const s = await step(200 - (await get()).tick);
  assert(s.stats.arrived > 0, `arrived ${s.stats.arrived}`);
  return `arrived ${s.stats.arrived}`;
});

await report.check('ts-stats-consistency', '통계와 실제 상태 일치', ['TS-R5'], async () => {
  for (let i = 0; i < 4; i += 1) consistent(await step(7));
  const s = await get();
  return `spawned ${s.stats.spawned}, arrived ${s.stats.arrived}, congestion ${s.stats.congestion}`;
});

await report.check('ts-server-state', '서버 측 독립 상태', ['TS-R6'], async () => {
  const before = (await get()).tick;
  const other = await http(BASE, 'POST', '/api/simulations', config);
  assert(other.status === 201, `두 번째 생성 HTTP ${other.status}`);
  await http(BASE, 'POST', `/api/simulations/${other.json.id}/step`, { ticks: 5 });
  const s = await get();
  assert(s.tick === before, `다른 시뮬레이션 진행이 영향을 줌 (${before} → ${s.tick})`);
  return '시뮬레이션별 상태 분리';
});

await report.check('ts-config', '설정 변경 반영', ['TS-R3'], async () => {
  ready();
  const next = { spawnIntervalTicks: 20, greenTicks: 10, redTicks: 10 };
  const r = await http(BASE, 'PUT', `${simPath}/config`, next);
  assert(r.status === 200, `HTTP ${r.status}`);
  const s = await get();
  assert(JSON.stringify(s.config) === JSON.stringify({ ...s.config, ...next }), `config ${JSON.stringify(s.config)}`);
  const align = (25 - (s.tick % 20)) % 20 || 20;
  const a = await step(align);
  assert(phase(a).every((p) => p === 'GREEN/RED'), `tick ${a.tick}: ${phase(a)}`);
  const b = await step(10);
  assert(phase(b).every((p) => p === 'RED/GREEN'), `tick ${b.tick}: ${phase(b)}`);
  const c = await step(40);
  assert(c.stats.spawned === b.stats.spawned + 8, `40틱 동안 생성 ${c.stats.spawned - b.stats.spawned}대 (기대 8)`);
  return '신호 주기와 생성 빈도 반영';
});

await report.check('ts-results', '결과 저장·조회', ['TS-R7'], async () => {
  ready();
  const s = await get();
  const r = await http(BASE, 'POST', `${simPath}/results`);
  assert(r.status === 201, `HTTP ${r.status}`);
  savedResult = r.json;
  resultId = r.json.id;
  assert(r.json.tick === s.tick, `tick ${r.json.tick} != ${s.tick}`);
  assert(JSON.stringify(r.json.stats) === JSON.stringify(s.stats), '저장 통계가 현재 통계와 다름');
  const list = await http(BASE, 'GET', '/api/results');
  assert(list.status === 200 && list.json.some((x) => String(x.id) === String(resultId)), '목록에 없음');
  const one = await http(BASE, 'GET', `/api/results/${resultId}`);
  assert(one.status === 200 && JSON.stringify(one.json.stats) === JSON.stringify(s.stats), '재조회 통계 불일치');
  const missing = await http(BASE, 'GET', '/api/results/999999999');
  assert(missing.status === 404, `없는 결과 HTTP ${missing.status}`);
  return `결과 ${resultId}`;
});

await report.check('ts-run-pause', '실시간 실행과 일시정지', ['TS-R4'], async () => {
  ready();
  const start = await http(BASE, 'POST', `${simPath}/start`);
  assert(start.status === 200 && start.json.status === 'RUNNING', `start ${start.status} ${start.json?.status}`);
  const t0 = start.json.tick;
  await sleep(1500);
  const running = await get();
  assert(running.tick - t0 >= 8 && running.tick - t0 <= 25, `1.5초 동안 ${running.tick - t0}틱 진행 (기대 약 15)`);
  const pause = await http(BASE, 'POST', `${simPath}/pause`);
  assert(pause.status === 200 && pause.json.status === 'PAUSED', `pause ${pause.json?.status}`);
  const t1 = (await get()).tick;
  await sleep(1000);
  const t2 = (await get()).tick;
  assert(t1 === t2, `일시정지 중 진행 (${t1} → ${t2})`);
  return `실행 ${running.tick - t0}틱/1.5초, 일시정지 유지`;
});

await report.check('ts-reset', '초기화', ['TS-R4'], async () => {
  ready();
  const r = await http(BASE, 'POST', `${simPath}/reset`);
  assert(r.status === 200, `HTTP ${r.status}`);
  const s = r.json;
  assert(s.status === 'READY' && s.tick === 0 && s.vehicles.length === 0, `status ${s.status} tick ${s.tick} vehicles ${s.vehicles.length}`);
  assert(s.stats.spawned === 0 && s.stats.arrived === 0, '통계 미초기화');
  assert(s.config.spawnIntervalTicks === 20 && s.config.greenTicks === 10, '설정이 유지되지 않음');
  return '초기화와 설정 유지';
});

await report.check('ts-ui-served', '프론트엔드 화면 제공', ['TS-R8'], async () => {
  const res = await fetch(`${BASE}/`);
  const html = await res.text();
  assert(res.status === 200 && /<script/i.test(html), `HTTP ${res.status}`);
  return '/ 제공';
});

await server.proc.stop();
await sleep(2000);
await report.check('ts-results-persist', '재시작 후 결과 유지', ['TS-R7'], async () => {
  assert(resultId != null, '저장 결과 없음');
  server = await startJar(built.jar, '/work/run');
  assert(server.ok, '재시작 실패');
  const one = await http(BASE, 'GET', `/api/results/${resultId}`);
  assert(one.status === 200, `HTTP ${one.status}`);
  assert(JSON.stringify(one.json.stats) === JSON.stringify(savedResult.stats), '재시작 후 통계 불일치');
  return '재시작 후 조회 성공';
});
await server.proc.stop();

report.notRun(CHECKS, '선행 단계 실패로 실행하지 않음');
report.print();
