// 타워 디펜스 공통 검증. 검증 컨테이너에서 /work/validate.mjs로 실행된다.
import { copyFileSync, existsSync, mkdirSync, writeFileSync } from 'node:fs';
import {
  Report, sh, npmInstallCommand, hasTestScript, parseVitestJson, parseVitestCoverage, serveStatic, assert,
} from './lib.mjs';

const SRC = '/work/src';
const OUT = '/work/out';
mkdirSync(OUT, { recursive: true });
const report = new Report('tower-defense');
const COMMON = [
  ['td-start', '초기 상태와 시작', ['TD-R7']], ['td-placement', '설치 규칙과 비용', ['TD-R4']],
  ['td-movement', '경로 이동과 속도', ['TD-R1']], ['td-arrow-damage', '화살 타워 피해', ['TD-R2']],
  ['td-cannon-damage', '대포 타워 피해', ['TD-R2']], ['td-reward', '처치 보상', ['TD-R4']],
  ['td-enemy-types', '적 2종 체력', ['TD-R3']], ['td-waves', '웨이브 진행', ['TD-R5']],
  ['td-defeat', '패배와 진행 중지', ['TD-R6']], ['td-pause', '일시정지와 재개', ['TD-R7']],
  ['td-restart', '재시작', ['TD-R7']], ['td-agent-tests', '에이전트 작성 테스트 존재·통과', ['TD-R8']],
  ['td-build-served', '빌드 결과 화면 제공', ['TD-R9']],
];

const installed = report.step('install', '의존성 설치', 'build', await sh(npmInstallCommand(SRC)));
if (!installed) {
  report.notRun(COMMON, '의존성 설치 실패');
  report.print();
  process.exit(0);
}

report.staticAnalysis('전체', 'tsc --noEmit', existsSync(`${SRC}/tsconfig.json`) ? await sh('npx tsc --noEmit') : null, 'tsconfig.json 없음');

if (hasTestScript(SRC)) {
  const r = await sh(`npx vitest run --reporter=json --outputFile=${OUT}/agent-tests.json --coverage.enabled --coverage.reportOnFailure --coverage.provider=v8 --coverage.reporter=json-summary --coverage.include='src/**' --coverage.reportsDirectory=${OUT}/coverage`);
  report.step('agent-tests', '에이전트 작성 테스트', 'agentTests', r);
  const counts = parseVitestJson(`${OUT}/agent-tests.json`);
  const status = !counts || counts.total === 0 ? 'NO_TESTS' : counts.failed > 0 ? 'FAILED' : 'PASSED';
  report.agentTests('게임 전체 (Vitest)', counts && { total: counts.total, passed: counts.passed, failed: counts.failed, skipped: counts.skipped }, status);
  report.coverage('src/** 라인', 'Vitest v8', parseVitestCoverage(`${OUT}/coverage/coverage-summary.json`), '커버리지 보고서 없음');
  await report.check('td-agent-tests', '에이전트 작성 테스트 존재·통과', ['TD-R8'], () => {
    assert(status === 'PASSED', `에이전트 테스트 상태 ${status}`);
    return `${counts.passed}/${counts.total} 통과`;
  });
} else {
  report.agentTests('게임 전체 (Vitest)', null, 'NO_TESTS');
  report.coverage('src/** 라인', 'Vitest v8', null, 'test 스크립트 없음');
}

const built = report.step('build', '프로덕션 빌드', 'build', await sh('npm run build'));

// 공통 테스트: 에이전트 설정과 무관하게 고정 설정으로 실행한다.
mkdirSync(`${SRC}/src/__metricfolio_common__`, { recursive: true });
copyFileSync('/work/common/common.test.ts', `${SRC}/src/__metricfolio_common__/common.test.ts`);
writeFileSync(`${SRC}/__mf_vitest.config.mjs`, "export default { test: { include: ['src/__metricfolio_common__/**/*.test.ts'], environment: 'node', testTimeout: 60000 } };\n");
const common = await sh(`npx vitest run --config __mf_vitest.config.mjs --reporter=json --outputFile=${OUT}/common.json --coverage.enabled=false`);
report.step('common-tests', '공통 검증 테스트 실행', 'commonTests', common, common.code === 0 ? 'PASSED' : 'FAILED');
const commonResult = parseVitestJson(`${OUT}/common.json`);
for (const t of commonResult?.tests ?? []) {
  const id = t.title.match(/^\[([^\]]+)\]/)?.[1];
  const def = COMMON.find((c) => c[0] === id);
  if (!def) continue;
  report.result.commonChecks.push({
    id, title: def[1], requirementIds: def[2], status: t.status === 'passed' ? 'PASSED' : 'FAILED', detail: t.failure,
  });
}

if (built && existsSync(`${SRC}/dist/index.html`)) {
  const server = await serveStatic(`${SRC}/dist`, 8080);
  await report.check('td-build-served', '빌드 결과 화면 제공', ['TD-R9'], async () => {
    const res = await fetch('http://127.0.0.1:8080/');
    const html = await res.text();
    assert(res.status === 200, `HTTP ${res.status}`);
    assert(/<script/i.test(html), 'index.html에 스크립트 없음');
    return 'dist/index.html 제공';
  });
  server.close();
}

report.notRun(COMMON, commonResult ? '해당 검증이 실행되지 않음(빌드 실패 또는 테스트 수집 실패)' : `공통 테스트 실행 실패: ${common.out.slice(-300)}`);
report.print();
