// 타워 디펜스 v2.0 공통 검증 (버전 2.0.0). 검증 컨테이너에서 /work/validate.mjs로 실행된다.
// 게임 코어 API·DOM 구조를 가정하지 않고, 빌드 결과를 실제 브라우저에서 열어 화면·네트워크만 관찰한다.
import { existsSync, mkdirSync } from 'node:fs';
import {
  Report, sh, npmInstallCommand, hasTestScript, parseVitestJson, parseVitestCoverage, assert,
} from './lib.mjs';
import { Unverified, judge, launch, openPage, colorStats, diffRatio, clickNamed, largestCanvas, clipShot, idleDrift, serveDist } from './browser.mjs';

const SRC = '/work/src';
const OUT = '/work/out';
mkdirSync(OUT, { recursive: true });
const report = new Report('tower-defense-v2');
const CHECKS = [
  ['td2-build-served', '빌드 결과 화면 제공', ['TD2-R7']], ['td2-no-errors', '화면 오류·실패한 요청 없음', ['TD2-R7']],
  ['td2-no-external', '외부 주소 요청 없음(에셋 포함)', ['TD2-R7']], ['td2-render', 'Canvas 게임 화면 렌더링', ['TD2-R1']],
  ['td2-tower-place', '타워 선택·배치 반응', ['TD2-R1']], ['td2-running', '시작 후 게임 화면 진행', ['TD2-R5']],
  ['td2-agent-tests', '에이전트 작성 테스트 존재·통과', ['TD2-R8']],
];
const TOWER = /타워|화살|대포|둔화|슬로우|포탑|tower|arrow|cannon|slow|archer|turret|frost|ice|fire/i;
const START = /시작|스타트|웨이브|플레이|start|play|begin|wave|go/i;

if (!report.step('install', '의존성 설치', 'build', await sh(npmInstallCommand(SRC)))) {
  report.notRun(CHECKS, '의존성 설치 실패');
  report.print();
  process.exit(0);
}

report.staticAnalysis('전체', 'tsc --noEmit', existsSync(`${SRC}/tsconfig.json`) ? await sh('npx tsc --noEmit') : null, 'tsconfig.json 없음');

if (hasTestScript(SRC)) {
  const r = await sh(`npx vitest run --reporter=json --outputFile=${OUT}/agent-tests.json --coverage.enabled --coverage.reportOnFailure --coverage.provider=v8 --coverage.reporter=json-summary --coverage.include='src/**' --coverage.reportsDirectory=${OUT}/coverage`);
  report.step('agent-tests', '에이전트 작성 테스트', 'agentTests', r);
  const counts = parseVitestJson(`${OUT}/agent-tests.json`);
  const status = !counts || counts.total === 0 || counts.passed === 0 ? 'NO_TESTS' : counts.failed > 0 ? 'FAILED' : 'PASSED';
  report.agentTests('게임 전체 (Vitest)', counts && { total: counts.total, passed: counts.passed, failed: counts.failed, skipped: counts.skipped }, status);
  report.coverage('src/** 라인', 'Vitest v8', parseVitestCoverage(`${OUT}/coverage/coverage-summary.json`), '커버리지 보고서 없음');
  await report.check('td2-agent-tests', '에이전트 작성 테스트 존재·통과', ['TD2-R8'], () => {
    assert(status === 'PASSED', `에이전트 테스트 상태 ${status}`);
    return `${counts.passed}/${counts.total} 통과`;
  });
} else {
  report.agentTests('게임 전체 (Vitest)', null, 'NO_TESTS');
  report.coverage('src/** 라인', 'Vitest v8', null, 'test 스크립트 없음');
}

const built = report.step('build', '프로덕션 빌드', 'build', await sh('npm run build'));
if (!built || !existsSync(`${SRC}/dist/index.html`)) {
  report.notRun(CHECKS, '빌드 실패 또는 dist/index.html 없음');
  report.print();
  process.exit(0);
}

const server = await serveDist(`${SRC}/dist`, 8080);
const browser = await launch();
let session = null;
try {
  session = await openPage(browser, 'http://127.0.0.1:8080/');
  const { page, seen } = session;

  await judge(report, 'td2-build-served', '빌드 결과 화면 제공', ['TD2-R7'], async () => {
    const html = await page.content();
    assert(/<script/i.test(html), 'index.html에 스크립트 없음');
    assert((await page.evaluate(() => document.body.innerText.length + document.querySelectorAll('canvas').length)) > 0, '화면이 비어 있음');
    return 'dist/index.html 제공';
  });

  let box = null;
  await judge(report, 'td2-render', 'Canvas 게임 화면 렌더링', ['TD2-R1'], async () => {
    box = await largestCanvas(page);
    assert(box, '화면에 충분한 크기(100px 이상)의 Canvas가 없음');
    const stats = colorStats(await clipShot(page, box));
    assert(stats.distinctColors >= 16 && stats.dominantRatio < 0.97, `단색에 가까운 화면(색 ${stats.distinctColors}종, 최다 색 ${(stats.dominantRatio * 100).toFixed(0)}%)`);
    return `Canvas ${Math.round(box.width)}×${Math.round(box.height)}, 색 ${stats.distinctColors}종`;
  });

  await judge(report, 'td2-tower-place', '타워 선택·배치 반응', ['TD2-R1'], async () => {
    assert(box, '렌더링된 Canvas가 없음');
    // 배치 전부터 화면이 스스로 움직이는 게임(애니메이션)에서는 입력 때문의 변화와 구분되어야 한다.
    const idle = await idleDrift(page, box);
    const before = await clipShot(page, box);
    const picked = await clickNamed(page, TOWER);
    if (!picked) {
      const loc = page.locator('button, [role=button], li, img').filter({ hasText: TOWER });
      if (!(await loc.count())) throw new Unverified('타워 이름으로 찾을 수 있는 선택 컨트롤을 찾지 못함(자동 판정 불가)');
      try { await loc.first().click({ timeout: 4000 }); } catch { throw new Unverified('타워 선택 컨트롤을 누르지 못함(자동 판정 불가)'); }
    }
    let best = 0;
    for (const [fx, fy] of [[0.3, 0.3], [0.5, 0.4], [0.7, 0.6], [0.4, 0.7], [0.6, 0.25]]) {
      await page.mouse.click(box.x + box.width * fx, box.y + box.height * fy);
      await page.waitForTimeout(400);
      best = Math.max(best, diffRatio(before, await clipShot(page, box)));
    }
    if (best > 0.002 + idle * 2) return `타워 컨트롤 선택 후 Canvas 클릭으로 화면 ${(best * 100).toFixed(1)}% 변화(입력 없을 때 ${(idle * 100).toFixed(1)}%)`;
    throw new Unverified(`타워 컨트롤을 선택해 Canvas를 클릭했지만 입력 때문이라고 할 화면 변화를 관찰하지 못함(${(best * 100).toFixed(1)}% / 입력 없을 때 ${(idle * 100).toFixed(1)}%, 자동 판정 불가)`);
  });

  await judge(report, 'td2-running', '시작 후 게임 화면 진행', ['TD2-R5'], async () => {
    assert(box, '렌더링된 Canvas가 없음');
    // 시작 전부터 움직이는 화면이면 시작 컨트롤 덕분이라고 판정할 수 없다.
    const idle = await idleDrift(page, box, 1500);
    const started = await clickNamed(page, START);
    if (!started) throw new Unverified('시작 컨트롤을 이름으로 찾지 못하거나 누르지 못함(자동 판정 불가)');
    const first = await clipShot(page, box);
    await page.waitForTimeout(2500);
    const second = await clipShot(page, box);
    await page.waitForTimeout(2500);
    const third = await clipShot(page, box);
    const moved = Math.max(diffRatio(first, second), diffRatio(second, third));
    if (idle > 0.001) {
      if (moved > idle * 3) return `시작 후 화면 ${(moved * 100).toFixed(1)}% 변화(시작 전 ${(idle * 100).toFixed(1)}%)`;
      throw new Unverified(`시작 전부터 화면이 움직여 시작 컨트롤의 효과를 구분하지 못함(${(moved * 100).toFixed(1)}% / 시작 전 ${(idle * 100).toFixed(1)}%, 자동 판정 불가)`);
    }
    assert(moved > 0.001, `시작 컨트롤을 누른 뒤 5초 동안 화면 변화 ${(moved * 100).toFixed(3)}%(적·투사체 등 움직임이 관찰되지 않음)`);
    return `시작 후 화면 ${(moved * 100).toFixed(1)}% 변화`;
  });

  // 오류·외부 요청은 실제 조작(타워 배치·시작)이 끝난 뒤에 판정한다.
  await judge(report, 'td2-no-errors', '화면 오류·실패한 요청 없음(조작 후 포함)', ['TD2-R7'], async () => {
    assert(seen.pageErrors.length === 0, `처리되지 않은 오류: ${seen.pageErrors.slice(0, 3).join(' | ')}`);
    assert(seen.failed.length === 0, `실패한 요청: ${[...new Set(seen.failed)].slice(0, 5).join(', ')}`);
    return '오류 없음';
  });
  await judge(report, 'td2-no-external', '외부 주소 요청 없음(에셋 포함)', ['TD2-R7'], async () => {
    assert(seen.external.length === 0, `외부 요청: ${[...new Set(seen.external)].slice(0, 5).join(', ')}`);
    return `요청 ${seen.requests.length}건 모두 로컬`;
  });
} finally {
  await session?.context.close().catch(() => {});
  await browser.close().catch(() => {});
  server.close();
}

report.notRun(CHECKS, '선행 단계 실패로 실행하지 않음');
report.print();
