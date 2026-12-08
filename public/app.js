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
    link.append(el('strong', '', report.title), el('small', '', report.series));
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
    for (const value of row) entry.insertCell().textContent = show(value);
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
function draw(canvas, block) {
  const width = canvas.clientWidth;
  if (width < 60) return;
  const bar = block.type === 'bar';
  const height = bar ? Math.max(108, block.points.length * 41 + 20) : 222;
  const scale = devicePixelRatio || 1;
  canvas.width = width * scale;
  canvas.height = height * scale;
  const ctx = canvas.getContext('2d');
  ctx.scale(scale, scale);
  ctx.font = '12px system-ui';
  ctx.fillStyle = '#465d66';
  const values = block.points.map(point => point.value).filter(value => value !== null);
  if (!values.length) {
    ctx.fillText('표시할 측정값이 없습니다.', 4, 25);
    return;
  }
  const low = Math.min(0, ...values);
  const high = Math.max(0, ...values);
  const range = high - low || 1;
  const grid = (x1, y1, x2, y2, color) => {
    ctx.strokeStyle = color;
    ctx.beginPath();
    ctx.moveTo(x1, y1);
    ctx.lineTo(x2, y2);
    ctx.stroke();
  };
  const ink = '#16796a';
  if (bar) {
    const left = Math.min(165, width * 0.36);
    const right = Math.min(105, width * 0.25);
    const x = value => left + (value - low) / range * (width - left - right);
    grid(x(0), 5, x(0), height - 12, '#ccd9d8');
    block.points.forEach(({ label, value }, index) => {
      const y = 24 + index * 41;
      ctx.fillStyle = '#465d66';
      ctx.fillText(label, 0, y + 4, left - 7);
      if (value !== null) {
        ctx.fillStyle = ink;
        ctx.fillRect(Math.min(x(0), x(value)), y - 8, Math.max(Math.abs(x(value) - x(0)), 2), 16);
      }
      ctx.fillStyle = '#465d66';
      ctx.fillText(measure(value, block.unit), Math.max(x(0), x(value)) + 6, y + 4, right - 7);
    });
    return;
  }
  const plotY = value => 14 + (1 - (value - low) / range) * (height - 50);
  const plotX = index => 57 + (block.points.length === 1 ? 0.5 : index / (block.points.length - 1)) * (width - 84);
  for (let tick = 0; tick <= 4; tick++) {
    const value = low + range * tick / 4;
    const y = plotY(value);
    grid(52, y, width - 7, y, '#dce6e3');
    ctx.fillText(show(value), 0, y + 4, 46);
  }
  let previous;
  const step = Math.max(1, Math.ceil(block.points.length / (width < 460 ? 3 : 6)));
  block.points.forEach(({ label, value }, index) => {
    const x = plotX(index);
    if (index % step === 0) {
      ctx.fillStyle = '#465d66';
      ctx.fillText(label, x - 20, height - 10, 42);
    }
    if (value === null) {
      previous = undefined;
      return;
    }
    const y = plotY(value);
    if (previous) grid(previous.x, previous.y, x, y, ink);
    ctx.beginPath();
    ctx.fillStyle = ink;
    ctx.arc(x, y, 4, 0, Math.PI * 2);
    ctx.fill();
    previous = { x, y };
  });
}
function chart(block) {
  const section = el('div');
  const canvas = el('canvas');
  canvas.setAttribute('aria-hidden', 'true');
  const details = el('details');
  details.append(el('summary', '', '차트 데이터 보기'),
    table(block.title, ['구분', block.unit || '값'], block.points.map(point => [point.label, point.value])));
  section.append(canvas, details);
  new ResizeObserver(() => draw(canvas, block)).observe(section);
  return section;
}
function renderBlock(block) {
  const panel = el('section', `panel ${block.span === 'half' ? 'half' : ''} ${block.type === 'metrics' ? 'metric-panel' : ''}`);
  panel.append(el('h2', '', block.title));
  if (block.type === 'metrics') panel.append(cards(block.items));
  if (block.type === 'table') panel.append(table(block.title, block.columns, block.rows));
  if (block.type === 'bar' || block.type === 'line') panel.append(chart(block));
  if (block.type === 'text') panel.append(el('p', 'copy', block.body));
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
  for (const candidate of candidates) {
    const option = el('option', '', candidate.title);
    option.value = candidate.id;
    select.append(option);
  }
  const baseline = params.get('baseline');
  if (candidates.some(candidate => candidate.id === baseline)) select.value = baseline;
  form.append(label, select, el('button', 'secondary', '비교'));
  form.addEventListener('submit', event => {
    event.preventDefault();
    location.href = url(report.id, select.value);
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
