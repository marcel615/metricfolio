// 인터랙티브 우주 탐사 v2.0 공통 검증 (버전 2.0.0). 검증 컨테이너에서 /work/validate.mjs로 실행된다.
// API 경로·DOM·데이터 모델을 가정하지 않고, 실제 브라우저의 화면·네트워크와 파일 DB만 관찰한다.
import { readFileSync } from 'node:fs';
import { Report, sh, assert, sleep } from './lib.mjs';
import { buildAndTest, agentTestsPassed } from './spring-react.mjs';
import {
  Unverified, judge, launch, openPage, colorStats, diffRatio, shot, visibleText, clickNamed, startJarAt, sourceMentions,
} from './browser.mjs';

const BASE = 'http://127.0.0.1:8080';
const planets = JSON.parse(readFileSync('/work/common/data/planets.json', 'utf8'));
const missions = JSON.parse(readFileSync('/work/common/data/missions.json', 'utf8'));
const report = new Report('space-explorer-v2');
const CHECKS = [
  ['se2-served', '메인 화면 제공', ['SE2-R8']], ['se2-no-errors', '화면 오류·실패한 요청 없음', ['SE2-R8']],
  ['se2-no-external', '외부 주소 요청 없음(에셋 포함)', ['SE2-R8']], ['se2-render', '우주 화면 렌더링', ['SE2-R1']],
  ['se2-scroll-scene', '스크롤에 따른 장면 전환', ['SE2-R1']], ['se2-planets-text', '8개 행성 정보 표시', ['SE2-R2']],
  ['se2-missions-text', '탐사 임무 정보 표시', ['SE2-R4']], ['se2-db-file', 'H2 파일 DB 생성', ['SE2-R5']],
  ['se2-favorites-persist', '즐겨찾기 서버 재시작 후 유지', ['SE2-R5']], ['se2-pointer', '마우스 움직임에 반응하는 효과', ['SE2-R6']],
  ['se2-responsive', '데스크톱·모바일 렌더링과 가로 넘침', ['SE2-R7']], ['se2-attribution', '에셋 출처·라이선스 표기', ['SE2-R8']],
  ['se2-agent-tests', '에이전트 작성 테스트 존재·통과', ['SE2-R9']],
];
const FAVORITE = /즐겨찾기|관심|북마크|찜|favorite|favourite|bookmark|star|save/i;

const built = await buildAndTest(report);
const tests = agentTestsPassed(report);
await report.check('se2-agent-tests', '에이전트 작성 테스트 존재·통과', ['SE2-R9'], () => { assert(tests.ok, tests.summary); return tests.summary; });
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
let mobile = null;
try {
  session = await openPage(browser, `${BASE}/`);
  const { page, seen } = session;

  await judge(report, 'se2-served', '메인 화면 제공', ['SE2-R8'], async () => {
    const html = await page.content();
    assert(/<script/i.test(html), '스크립트가 없는 화면');
    assert((await page.evaluate(() => document.body.innerText.length + document.querySelectorAll('canvas,img').length)) > 0, '화면이 비어 있음');
    return await page.title();
  });

  await judge(report, 'se2-render', '우주 화면 렌더링', ['SE2-R1'], async () => {
    const stats = colorStats(await shot(page));
    assert(stats.distinctColors >= 24 && stats.dominantRatio < 0.985, `단색에 가까운 화면(색 ${stats.distinctColors}종, 최다 색 ${(stats.dominantRatio * 100).toFixed(0)}%)`);
    return `색 ${stats.distinctColors}종, 평균 밝기 ${(stats.meanLuma * 100).toFixed(0)}%`;
  });

  await judge(report, 'se2-pointer', '마우스 움직임에 반응하는 효과', ['SE2-R6'], async () => {
    await page.mouse.move(40, 40);
    await page.waitForTimeout(600);
    const a = await shot(page);
    await page.waitForTimeout(1000);
    const idle = diffRatio(a, await shot(page));
    for (let i = 0; i < 20; i++) await page.mouse.move(40 + i * 55, 60 + (i % 5) * 120);
    await page.waitForTimeout(500);
    const b = await shot(page);
    await page.mouse.move(40, 40);
    await page.waitForTimeout(400);
    const moved = diffRatio(a, b);
    if (moved > idle + 0.004) return `포인터 이동 시 화면 ${(moved * 100).toFixed(1)}% 변화(가만히 둘 때 ${(idle * 100).toFixed(1)}%)`;
    throw new Unverified(`포인터 이동으로 인한 화면 변화를 가만히 둘 때와 구분하지 못함(${(moved * 100).toFixed(1)}% / ${(idle * 100).toFixed(1)}%, 자동 판정 불가)`);
  });

  await judge(report, 'se2-scroll-scene', '스크롤에 따른 장면 전환', ['SE2-R1'], async () => {
    await page.mouse.move(640, 400);
    await page.evaluate(() => window.scrollTo(0, 0));
    await page.waitForTimeout(500);
    let prev = await shot(page);
    const diffs = [];
    for (let i = 0; i < 6; i++) {
      await page.mouse.wheel(0, 700);
      await page.waitForTimeout(900);
      const next = await shot(page);
      diffs.push(diffRatio(prev, next));
      prev = next;
    }
    const changed = diffs.filter((d) => d > 0.04).length;
    assert(Math.max(...diffs) > 0.01, `스크롤해도 화면이 변하지 않음(변화율 ${diffs.map((d) => (d * 100).toFixed(1)).join('/')}%)`);
    assert(changed >= 3, `큰 장면 전환이 ${changed}회뿐(변화율 ${diffs.map((d) => (d * 100).toFixed(0)).join('/')}%) — 스크롤 구간 대부분에서 화면이 거의 같음`);
    return `6회 스크롤 중 ${changed}회 큰 변화(${diffs.map((d) => (d * 100).toFixed(0)).join('/')}%)`;
  });

  const text = await visibleText(page, 10);
  const wheelText = [];
  await page.evaluate(() => window.scrollTo(0, 0));
  for (let i = 0; i < 8; i++) {
    await page.mouse.wheel(0, 700);
    await page.waitForTimeout(500);
    wheelText.push(await page.evaluate(() => document.body.innerText));
  }
  const all = `${text}\n${wheelText.join('\n')}`.toLowerCase();

  await judge(report, 'se2-planets-text', '8개 행성 정보 표시', ['SE2-R2'], async () => {
    const missing = planets.filter((p) => !all.includes(p.name.toLowerCase()) && !all.includes(p.nameEn.toLowerCase())).map((p) => p.name);
    if (missing.length) throw new Unverified(`첫 화면 탐색에서 찾지 못한 행성: ${missing.join(', ')} (상세 화면·캔버스 텍스트는 자동 판정 불가)`);
    return `8개 행성 이름 모두 화면에서 확인`;
  });
  await judge(report, 'se2-missions-text', '탐사 임무 정보 표시', ['SE2-R4'], async () => {
    const found = missions.filter((m) => all.includes(m.name.toLowerCase()) || all.includes(m.nameEn.toLowerCase()));
    if (found.length < Math.ceil(missions.length / 2)) throw new Unverified(`첫 화면 탐색에서 확인한 임무 ${found.length}/${missions.length}개(상세 화면·타임라인 조작은 자동 판정 불가)`);
    return `임무 ${found.length}/${missions.length}개 이름 확인`;
  });

  await judge(report, 'se2-db-file', 'H2 파일 DB 생성', ['SE2-R5'], async () => {
    const r = await sh("find /work/run /work/src /root /tmp -name '*.mv.db' -not -path '*/node_modules/*' 2>/dev/null | head -5", { cwd: '/' });
    assert(r.out.trim(), 'H2 파일 DB(*.mv.db)를 찾지 못함 — 기술 스택(H2 파일 모드)을 사용해 데이터를 파일로 저장해야 함');
    return r.out.trim().split('\n')[0];
  });

  await judge(report, 'se2-favorites-persist', '즐겨찾기 서버 재시작 후 유지', ['SE2-R5'], async () => {
    await page.evaluate(() => window.scrollTo(0, 0));
    await page.waitForTimeout(500);
    const control = page.getByRole('button', { name: FAVORITE }).first();
    if (!(await control.count()) || !(await control.isVisible().catch(() => false))) {
      throw new Unverified('메인 화면에서 즐겨찾기 컨트롤을 이름으로 찾지 못함(자동 판정 불가)');
    }
    const snap = () => control.evaluate((el) => `${el.className}|${el.getAttribute('aria-pressed')}|${el.getAttribute('aria-checked')}|${el.getAttribute('aria-label')}|${el.textContent}`);
    const before = await snap();
    await control.click({ timeout: 5000 });
    await page.waitForTimeout(1200);
    const afterClick = await snap();
    if (afterClick === before) throw new Unverified('즐겨찾기 컨트롤을 눌렀지만 컨트롤 상태 변화를 관찰하지 못함(자동 판정 불가)');
    await server.proc.stop();
    await sleep(2000);
    server = await startJarAt(built.jar, '/work/run');
    assert(server.ok, '재시작 실패');
    await page.reload({ waitUntil: 'load' });
    await page.waitForTimeout(1500);
    const again = page.getByRole('button', { name: FAVORITE }).first();
    const afterRestart = await again.evaluate((el) => `${el.className}|${el.getAttribute('aria-pressed')}|${el.getAttribute('aria-checked')}|${el.getAttribute('aria-label')}|${el.textContent}`);
    if (afterRestart === afterClick) return '재시작·새로고침 후에도 컨트롤 상태 유지';
    if (afterRestart === before) throw new Error('재시작 후 즐겨찾기 상태가 처음으로 돌아감(서버에 저장되지 않음)');
    throw new Unverified('재시작 후 컨트롤 상태가 이전 두 상태와 모두 달라 판정 불가');
  });

  await judge(report, 'se2-no-errors', '화면 오류·실패한 요청 없음', ['SE2-R8'], async () => {
    assert(seen.pageErrors.length === 0, `처리되지 않은 오류: ${seen.pageErrors.slice(0, 3).join(' | ')}`);
    assert(seen.failed.length === 0, `실패한 요청: ${[...new Set(seen.failed)].slice(0, 5).join(', ')}`);
    return '오류 없음';
  });
  await judge(report, 'se2-no-external', '외부 주소 요청 없음(에셋 포함)', ['SE2-R8'], async () => {
    assert(seen.external.length === 0, `외부 요청: ${[...new Set(seen.external)].slice(0, 5).join(', ')}`);
    return `요청 ${seen.requests.length}건 모두 로컬`;
  });

  await judge(report, 'se2-attribution', '에셋 출처·라이선스 표기', ['SE2-R8'], async () => {
    const used = seen.requests.filter((u) => /\/2k_|solarsystemscope/i.test(u));
    if (!used.length) return '제공된 Solar System Scope 텍스처를 사용하지 않아 표기 의무 없음(요청 기준)';
    const inPage = /solar system scope/i.test(all) && /cc[ -]?by|creative commons/i.test(all);
    const inSource = sourceMentions('/work/src', /solar system scope/i).length > 0;
    assert(inPage || inSource, `제공 텍스처 ${used.length}건을 사용했지만 화면이나 저장소 문서에 'Solar System Scope'·CC BY 4.0 표기가 없음`);
    return `텍스처 ${used.length}건 사용, ${inPage ? '화면' : '저장소 문서'}에 출처 표기 확인`;
  });

  await judge(report, 'se2-responsive', '데스크톱·모바일 렌더링과 가로 넘침', ['SE2-R7'], async () => {
    const problems = [];
    for (const [label, opts] of [['데스크톱 1440×900', { width: 1440, height: 900 }], ['모바일 390×844', { width: 390, height: 844, mobile: true }]]) {
      mobile = await openPage(browser, `${BASE}/`, opts);
      const overflow = await mobile.page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
      const stats = colorStats(await shot(mobile.page));
      if (overflow > 8) problems.push(`${label}: 가로 넘침 ${overflow}px`);
      if (stats.distinctColors < 24 || stats.dominantRatio > 0.985) problems.push(`${label}: 단색에 가까운 화면`);
      if (mobile.seen.pageErrors.length) problems.push(`${label}: 화면 오류 ${mobile.seen.pageErrors[0]}`);
      await mobile.context.close();
      mobile = null;
    }
    assert(!problems.length, problems.join('; '));
    return '데스크톱·모바일 모두 가로 넘침 없이 렌더링';
  });
} finally {
  await mobile?.context.close().catch(() => {});
  await session?.context.close().catch(() => {});
  await browser.close().catch(() => {});
  await server.proc.stop();
}

report.notRun(CHECKS, '선행 단계 실패로 실행하지 않음');
report.print();
