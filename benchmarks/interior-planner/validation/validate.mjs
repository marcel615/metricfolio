// 3D 인테리어 설계 시뮬레이터 공통 검증 (버전 1.0.0). 검증 컨테이너에서 /work/validate.mjs로 실행된다.
// API 경로·DOM·데이터 모델을 가정하지 않고, 실제 브라우저에서 관찰할 수 있는 화면·네트워크와 PostgreSQL 상태만 확인한다.
import { Report, assert, sleep } from './lib.mjs';
import { buildAndTest, agentTestsPassed } from './spring-react.mjs';
import {
  Unverified, judge, launch, openPage, colorStats, diffRatio, shot, clickNamed, startPostgres, userTableRows,
  startJarAt, largestCanvas, clipShot, idleDrift } from './browser.mjs';

const BASE = 'http://127.0.0.1:8080';
const DB = 'interior';
const report = new Report('interior-planner');
const CHECKS = [
  ['ip-served', '메인 화면 제공', ['IP-R8']], ['ip-no-errors', '화면 오류·실패한 요청 없음', ['IP-R8']],
  ['ip-no-external', '외부 주소 요청 없음(에셋 포함)', ['IP-R8']], ['ip-render', '3D 장면 렌더링', ['IP-R1']],
  ['ip-camera', '카메라 회전·확대·축소 반응', ['IP-R1']], ['ip-furniture-place', '가구 선택·배치 반응', ['IP-R3']],
  ['ip-db-schema', 'PostgreSQL에 앱 스키마 생성', ['IP-R7']], ['ip-save-persist', '저장 조작 후 DB 행 증가와 재시작 후 유지', ['IP-R7']],
  ['ip-restore', '저장한 설계가 다시 불러와 복원됨', ['IP-R7']],
  ['ip-agent-tests', '에이전트 작성 테스트 존재·통과', ['IP-R9']],
];
const FURNITURE = /소파|침대|책상|의자|테이블|탁자|수납|선반|캐비닛|조명|램프|바구니|가구|sofa|bed|desk|chair|table|cabinet|shelf|shelves|lamp|basket|furniture/i;

try {
  await startPostgres({ db: DB, user: 'interior', password: 'interior' });
} catch (e) {
  report.step('postgres', 'PostgreSQL 준비', 'start', { code: 1, durationMs: 0, out: String(e.message) });
  report.notRun(CHECKS, 'PostgreSQL을 준비하지 못해 실행하지 않음(검증 환경 오류)');
  report.print();
  process.exit(0);
}

const built = await buildAndTest(report);
const tests = agentTestsPassed(report);
await report.check('ip-agent-tests', '에이전트 작성 테스트 존재·통과', ['IP-R9'], () => { assert(tests.ok && report.result.agentTests.some((t) => t.status === 'PASSED' && (t.passed ?? 0) > 0), tests.summary); return tests.summary; });
if (!built) {
  report.notRun(CHECKS, '빌드 실패로 실행하지 않음');
  report.print();
  process.exit(0);
}

let server = await startJarAt(built.jar, '/work/run');
report.step('start', '애플리케이션 시작', 'start', { code: server.ok ? 0 : 1, durationMs: 0, out: server.proc.output() });
if (!server.ok) {
  await server.proc.stop();
  report.notRun(CHECKS, '애플리케이션 시작 실패');
  report.print();
  process.exit(0);
}

const browser = await launch();
let session = null;
try {
  session = await openPage(browser, `${BASE}/`);
  const { page, seen } = session;

  await judge(report, 'ip-served', '메인 화면 제공', ['IP-R8'], async () => {
    const html = await page.content();
    assert(/<script|<canvas/i.test(html), '스크립트나 캔버스가 없는 화면');
    assert((await page.evaluate(() => document.body.innerText.length + document.querySelectorAll('canvas').length)) > 0, '화면이 비어 있음');
    return `${await page.title()}`;
  });

  let box = null;
  await judge(report, 'ip-render', '3D 장면 렌더링', ['IP-R1'], async () => {
    box = await largestCanvas(page);
    assert(box, '화면에 충분한 크기(100px 이상)의 캔버스가 없음');
    const stats = colorStats(await clipShot(page, box));
    assert(stats.distinctColors >= 24 && stats.dominantRatio < 0.97, `단색에 가까운 화면(색 ${stats.distinctColors}종, 최다 색 ${(stats.dominantRatio * 100).toFixed(0)}%)`);
    return `캔버스 ${Math.round(box.width)}×${Math.round(box.height)}, 색 ${stats.distinctColors}종`;
  });

  await judge(report, 'ip-camera', '카메라 회전·확대·축소 반응', ['IP-R1'], async () => {
    assert(box, '렌더링된 캔버스가 없음');
    const cx = box.x + box.width / 2; const cy = box.y + box.height / 2;
    const idle = await idleDrift(page, box);
    const before = await clipShot(page, box);
    await page.mouse.move(cx, cy);
    await page.mouse.down();
    for (let i = 1; i <= 12; i++) await page.mouse.move(cx + i * 12, cy + i * 4);
    await page.mouse.up();
    await page.waitForTimeout(800);
    const rotated = await clipShot(page, box);
    await page.mouse.move(cx, cy);
    for (let i = 0; i < 4; i++) await page.mouse.wheel(0, -300);
    await page.waitForTimeout(800);
    const zoomed = await clipShot(page, box);
    const r = diffRatio(before, rotated); const z = diffRatio(rotated, zoomed);
    if (idle > 0.002 && (r <= idle * 3 || z <= idle * 3)) throw new Unverified(`입력이 없어도 화면이 움직여(${(idle * 100).toFixed(1)}%) 카메라 조작의 효과를 구분하지 못함(자동 판정 불가)`);
    assert(r > 0.005, `드래그 후 화면 변화 ${(r * 100).toFixed(2)}%`);
    assert(z > 0.005, `휠 후 화면 변화 ${(z * 100).toFixed(2)}%`);
    return `회전 ${(r * 100).toFixed(1)}%, 확대 ${(z * 100).toFixed(1)}% 변화`;
  });

  await judge(report, 'ip-furniture-place', '가구 선택·배치 반응', ['IP-R3'], async () => {
    assert(box, '렌더링된 캔버스가 없음');
    const items = page.locator('button, [role=button], li, a, img, label').filter({ hasText: FURNITURE });
    const count = await items.count();
    if (count === 0) throw new Unverified('가구 이름으로 찾을 수 있는 선택 컨트롤을 찾지 못함(자동 판정 불가)');
    const idle = await idleDrift(page, box);
    for (let i = 0; i < Math.min(count, 6); i++) {
      const before = await clipShot(page, box);
      try { await items.nth(i).click({ timeout: 4000 }); } catch { continue; }
      for (const [fx, fy] of [[0.5, 0.5], [0.4, 0.55], [0.6, 0.5]]) {
        await page.mouse.click(box.x + box.width * fx, box.y + box.height * fy);
        await page.waitForTimeout(500);
      }
      const d = diffRatio(before, await clipShot(page, box));
      if (d > 0.003 + idle * 2) return `${i + 1}번째 가구 컨트롤 선택·클릭 후 화면 ${(d * 100).toFixed(1)}% 변화`;
    }
    throw new Unverified(`가구 컨트롤을 눌러 캔버스를 클릭했지만 입력 때문이라고 할 화면 변화를 관찰하지 못함(입력 없을 때 ${(idle * 100).toFixed(1)}%, 자동 판정 불가)`);
  });

  await judge(report, 'ip-db-schema', 'PostgreSQL에 앱 스키마 생성', ['IP-R7'], async () => {
    const { tables } = await userTableRows(DB);
    assert(tables.length > 0, 'PostgreSQL(interior)에 앱이 만든 테이블이 없음 — 영속성을 PostgreSQL로 구현해야 함');
    return `테이블 ${tables.join(', ')}`;
  });

  await judge(report, 'ip-save-persist', '설계 저장과 재시작 후 유지', ['IP-R7'], async () => {
    const before = (await userTableRows(DB)).rows;
    const clicked = await clickNamed(page, /저장|save/i);
    if (!clicked) throw new Unverified('저장 컨트롤을 이름으로 찾지 못함(자동 판정 불가)');
    await page.waitForTimeout(700);
    const field = page.locator('input[type=text], input:not([type])').filter({ visible: true }).first();
    if (await field.count()) {
      if (!(await field.inputValue().catch(() => 'x'))) await field.fill('metricfolio-validation').catch(() => {});
      await clickNamed(page, /저장|확인|ok|save|submit/i);
    }
    await page.waitForTimeout(1500);
    const after = (await userTableRows(DB)).rows;
    if (after <= before) throw new Unverified(`저장 컨트롤을 눌렀지만 DB 행 변화를 관찰하지 못함(행 ${before} → ${after}, 자동 판정 불가)`);
    await server.proc.stop();
    await sleep(2000);
    server = await startJarAt(built.jar, '/work/run');
    assert(server.ok, '재시작 실패');
    const kept = (await userTableRows(DB)).rows;
    assert(kept >= after, `재시작 후 데이터 감소(행 ${after} → ${kept})`);
    return `저장으로 행 ${before} → ${after}, 재시작 후 ${kept}(행 수만 관찰, 복원 여부는 ip-restore)`;
  });

  // 저장한 설계가 화면에 복원되는지(방·가구·설정)는 앱마다 불러오기 방식이 달라 자동으로 판정하지 않는다.
  // 행 수 증가만으로 설계 저장·불러오기가 구현되었다고 볼 수 없으므로 IP-R7은 사용자 평가·독립 리뷰로 확인한다.
  await judge(report, 'ip-restore', '저장한 설계가 다시 불러와 복원됨', ['IP-R7'], async () => {
    throw new Unverified('저장한 설계를 새 세션에서 불러와 방·가구·설정이 복원되는지는 자동 판정하지 않음(사용자 평가·리뷰에서 확인)');
  });

  // 오류·외부 요청은 실제 조작(카메라·배치·저장)이 끝난 뒤에 판정한다.
  await judge(report, 'ip-no-errors', '화면 오류·실패한 요청 없음(조작 후 포함)', ['IP-R8'], async () => {
    assert(seen.pageErrors.length === 0, `처리되지 않은 오류: ${seen.pageErrors.slice(0, 3).join(' | ')}`);
    assert(seen.failed.length === 0, `실패한 요청: ${[...new Set(seen.failed)].slice(0, 5).join(', ')}`);
    return '오류 없음';
  });
  await judge(report, 'ip-no-external', '외부 주소 요청 없음(에셋 포함)', ['IP-R8'], async () => {
    assert(seen.external.length === 0, `외부 요청: ${[...new Set(seen.external)].slice(0, 5).join(', ')}`);
    return `요청 ${seen.requests.length}건 모두 로컬`;
  });
} finally {
  await session?.context.close().catch(() => {});
  await browser.close().catch(() => {});
  await server.proc.stop();
}

report.notRun(CHECKS, '선행 단계 실패로 실행하지 않음');
report.print();
