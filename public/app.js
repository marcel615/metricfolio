import { chartSeries, renderPlot } from './charts.js';

const get = selector => document.querySelector(selector);
const view = get('#view');
const path = '/api/v1/reports';
const params = new URLSearchParams(location.search);
const format = new Intl.NumberFormat('ko-KR', { maximumSignificantDigits: 12 });
const date = new Intl.DateTimeFormat('ko-KR', { dateStyle: 'medium' });
let reports = [];
let active;

function el(tag, className, content) {
  const element = document.createElement(tag);
  if (className) element.className = className;
  if (content !== undefined) element.textContent = content;
  return element;
}
function show(value) {
  if (value === null) return '—';
  return typeof value === 'number' ? format.format(value) : String(value);
}
function measure(value, unit) {
  return value === null || !unit ? show(value) : `${show(value)} ${unit}`;
}
function url(id, baseline) {
  const query = new URLSearchParams({ report: id });
  if (baseline) query.set('baseline', baseline);
  return `/?${query}`;
}
async function api(endpoint, options) {
  const response = await fetch(endpoint, options);
  const payload = await response.json();
  if (!response.ok) throw new Error(payload.error);
  return payload;
}
function navigation() {
  get('#count').textContent = reports.length;
  const nav = get('#reports');
  const search = get('#filter').value.trim().toLowerCase();
  nav.replaceChildren();
  for (const report of reports.filter(item => `${item.title} ${item.series}`.toLowerCase().includes(search))) {
    const link = el('a');
    link.href = url(report.id);
    if (report.id === active) link.setAttribute('aria-current', 'page');
    link.append(el('strong', '', report.title));
    nav.append(link);
  }
  if (!nav.children.length) nav.append(el('p', '', search ? '검색 결과가 없습니다.' : '저장된 보고서가 없습니다.'));
}
function table(title, columns, rows) {
  const scroll = el('div', 'table-scroll');
  const result = el('table');
  result.append(el('caption', 'sr', title));
  const headings = result.createTHead().insertRow();
  for (const column of columns) {
    const cell = el('th', '', column);
    cell.scope = 'col';
    headings.append(cell);
  }
  const body = result.createTBody();
  for (const row of rows) {
    const entry = body.insertRow();
    for (const value of row) {
      const cell = entry.insertCell();
      cell.textContent = show(value);
      if (typeof value === 'number') cell.classList.add('number');
    }
  }
  if (!rows.length) scroll.append(el('p', 'copy', '표시할 행이 없습니다.'));
  scroll.append(result);
  return scroll;
}
function cards(items) {
  const group = el('dl', 'cards');
  for (const item of items) {
    const card = el('div', 'card');
    const value = el('dd', '', show(item.value));
    if (item.value !== null && item.unit) value.append(el('span', 'unit', item.unit));
    card.append(el('dt', '', item.label), value);
    group.append(card);
  }
  return group;
}
function chart(block) {
  const { labels, series } = chartSeries(block);
  const container = el('div', 'chart');
  const details = el('details', 'chart-data');
  const columns = ['구분', ...series.map(item => item.label)];
  const rows = labels.map((label, index) => [label, ...series.map(item => item.values[index])]);
  const unit = block.unit ? `단위 ${block.unit}` : '';
  if (unit) container.append(el('p', 'chart-unit', unit));
  details.append(el('summary', '', '차트 데이터 보기'), table(block.title, columns, rows));
  container.append(renderPlot(block.type, labels, series, show, value => measure(value, block.unit)), details);
  return container;
}

function analysis(block) {
  const group = el('div', 'analysis-items');
  for (const item of block.items) {
    const entry = el('div', 'analysis-item');
    const description = el('div', 'analysis-description');
    description.append(el('p', 'copy', item.body));
    if (item.evidence) {
      const evidence = el('div', 'evidence');
      evidence.append(el('span', 'evidence-label', '근거'), el('p', '', item.evidence));
      description.append(evidence);
    }
    entry.append(el('h3', '', item.heading), description);
    group.append(entry);
  }
  return group;
}

function renderBlock(block) {
  const panel = el('section', 'panel');
  if (block.span === 'half') panel.classList.add('half');
  if (block.type === 'metrics') panel.classList.add('metric-panel');
  if (block.type === 'analysis') {
    panel.classList.add('analysis-panel');
    if (block.emphasis) panel.classList.add('emphasis');
  }
  panel.append(el('h2', '', block.title));
  if (block.type === 'metrics') panel.append(cards(block.items));
  if (block.type === 'table') panel.append(table(block.title, block.columns, block.rows));
  if (block.type === 'bar' || block.type === 'line') panel.append(chart(block));
  if (block.type === 'text') panel.append(el('p', 'copy', block.body));
  if (block.type === 'analysis') panel.append(analysis(block));
  return panel;
}
async function comparison(report) {
  const candidates = reports.filter(item => item.series === report.series && item.id !== report.id);
  if (!candidates.length) return;
  const section = el('section', 'panel comparison');
  const form = el('form');
  const label = el('label', '', '비교 기준');
  label.htmlFor = 'baseline';
  const select = el('select');
  select.id = 'baseline';
  const placeholder = el('option', '', '기준 보고서를 선택하세요');
  placeholder.value = '';
  placeholder.disabled = true;
  select.append(placeholder);
  for (const candidate of candidates) {
    const option = el('option', '', candidate.title);
    option.value = candidate.id;
    select.append(option);
  }
  const baseline = params.get('baseline');
  select.value = candidates.some(candidate => candidate.id === baseline) ? baseline : '';
  const submit = el('button', 'secondary', '비교');
  submit.disabled = !select.value;
  select.addEventListener('change', () => { submit.disabled = !select.value; });
  form.append(label, select, submit);
  form.addEventListener('submit', event => {
    event.preventDefault();
    if (select.value) location.href = url(report.id, select.value);
  });
  section.append(form);
  view.append(section);
  if (!baseline) return;
  const clear = el('a', '', '비교 닫기');
  clear.href = url(report.id);
  form.append(clear);
  try {
    const query = new URLSearchParams({ baseline, target: report.id });
    const result = await api(`/api/v1/compare?${query}`);
    const rows = result.metrics.map(item => [
      item.label, measure(item.baseline, item.unit), measure(item.target, item.unit),
      `${item.delta > 0 ? '+' : ''}${measure(item.delta, item.unit === '%' ? '%p' : item.unit)}`
    ]);
    section.append(el('h2', '', '지표 비교'));
    if (rows.length) section.append(el('p', 'comparison-note', '변화량은 보고서에 저장된 값으로 계산합니다.'));
    section.append(rows.length
      ? table('지표 비교', ['지표', result.baseline, result.target, '변화량'], rows)
      : el('p', 'copy', '키와 단위가 일치하는 지표가 없습니다.'));
  } catch (error) {
    section.append(el('p', 'copy', error.message));
  }
}
function notice(message) {
  get('#status').hidden = false;
  get('#status').textContent = message;
}
get('#library-toggle').addEventListener('click', event => {
  const open = get('aside').classList.toggle('library-open');
  event.currentTarget.setAttribute('aria-expanded', String(open));
  if (open) get('#filter').focus();
});
get('#filter').addEventListener('input', navigation);
get('#import').addEventListener('click', () => get('#file').click());
get('#file').addEventListener('change', async event => {
  const input = event.currentTarget;
  if (!input.files.length) return;
  get('#import').disabled = true;
  try {
    const saved = await api(path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: input.files[0] });
    location.href = saved.url;
  } catch (error) {
    notice(error.message);
    input.value = '';
    get('#import').disabled = false;
  }
});

try {
  reports = await api(path);
  active = params.get('report') || reports[0]?.id;
  navigation();
  if (!active) {
    const empty = el('section', 'panel empty');
    empty.append(el('h1', '', '첫 분석을 가져오세요'), el('p', 'copy', 'JSON 파일을 가져오거나 에이전트 연결 안내에서 CLI 사용법을 확인하세요.'));
    view.append(empty);
  } else {
    const report = await api(`${path}/${encodeURIComponent(active)}`);
    document.title = `${report.title} · Metricfolio`;
    const header = el('header', 'report-head');
    const meta = el('div', 'meta');
    const timestamp = el('time', '', `저장일 ${date.format(new Date(report.createdAt))}`);
    timestamp.dateTime = report.createdAt;
    meta.append(el('span', 'series', report.series), timestamp);
    if (report.source) {
      const source = el(report.source.url ? 'a' : 'span', '', report.source.label);
      if (report.source.url) {
        source.href = report.source.url;
        source.target = '_blank';
        source.rel = 'noopener noreferrer';
      }
      meta.append(source);
    }
    header.append(el('h1', '', report.title), meta);
    if (report.summary) header.append(el('p', 'copy', report.summary));
    view.append(header);
    await comparison(report);
    const blocks = el('div', 'blocks');
    blocks.append(...report.blocks.map(renderBlock));
    view.append(blocks);
  }
} catch (error) {
  notice(error.message);
} finally {
  view.setAttribute('aria-busy', 'false');
}
