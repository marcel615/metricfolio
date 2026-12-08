export class InputError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}
const object = value => value !== null && typeof value === 'object' && !Array.isArray(value);
const text = (value, max) => typeof value === 'string' && value.trim().length > 0 && value.length <= max;
const id = value => typeof value === 'string' && /^[a-z0-9][a-z0-9-]{0,79}$/.test(value);
const numeric = value => Number.isFinite(value) && Math.abs(value) <= Number.MAX_SAFE_INTEGER;
const number = value => value === null || numeric(value);
const unit = value => typeof value === 'string' && value.length <= 30;
const array = (value, min, max) => Array.isArray(value) && value.length >= min && value.length <= max;

function check(condition, path, expectation) {
  if (!condition) throw new InputError(400, `${path}: ${expectation}`);
}

function validateChart(block, path) {
  check(unit(block.unit), `${path}.unit`, 'expected a unit');
  if (block.points !== undefined) {
    check(array(block.points, 1, 50) &&
      block.points.every(point => object(point) && text(point.label, 80) && number(point.value)),
    `${path}.points`, 'expected 1–50 labeled points with numeric or null values');
    return;
  }
  check(array(block.labels, 1, 50) && block.labels.every(label => text(label, 80)),
    `${path}.labels`, 'expected 1–50 category labels');
  check(array(block.series, 1, 6), `${path}.series`, 'expected 1–6 series');
  const labels = new Set();
  block.series.forEach((series, index) => {
    const seriesPath = `${path}.series[${index}]`;
    check(object(series) && text(series.label, 80) && !labels.has(series.label.trim()),
      `${seriesPath}.label`, 'expected a unique series label');
    check(Array.isArray(series.values) && series.values.length === block.labels.length && series.values.every(number),
      `${seriesPath}.values`, 'expected one numeric or null value per category');
    labels.add(series.label.trim());
  });
}

export function validate(report) {
  check(object(report), 'report', 'expected an object');
  check(report.version === 1, 'version', 'expected 1');
  check(id(report.id) && id(report.series), 'id, series', 'expected identifiers with lowercase letters, digits and hyphens');
  check(text(report.title, 160), 'title', 'expected text (1–160 characters)');
  check(report.summary === undefined || text(report.summary, 4000), 'summary', 'expected text (1–4000 characters)');
  if (report.source !== undefined) {
    check(object(report.source) && text(report.source.label, 160), 'source.label', 'expected text');
    if (report.source.url !== undefined) {
      let protocol;
      try { protocol = new URL(report.source.url).protocol; } catch { /* Reject below. */ }
      check(text(report.source.url, 2000) && ['https:', 'http:'].includes(protocol), 'source.url', 'expected an HTTP(S) URL');
    }
  }
  check(array(report.blocks, 1, 30), 'blocks', 'expected 1–30 blocks');
  const keys = new Set();
  report.blocks.forEach((block, index) => {
    const path = `blocks[${index}]`;
    check(object(block) && text(block.title, 160), path, 'expected a block with a title');
    check(block.span === undefined || ['half', 'full'].includes(block.span), `${path}.span`, 'expected half or full');
    switch (block.type) {
      case 'metrics':
        check(array(block.items, 1, 12), `${path}.items`, 'expected 1–12 metrics');
        for (const item of block.items) {
          check(object(item) && id(item.key) && !keys.has(item.key), `${path}.items.key`, 'expected a unique metric identifier');
          check(text(item.label, 160) && unit(item.unit) && number(item.value), `${path}.items`, 'expected a label, unit, and a finite number or null');
          keys.add(item.key);
        }
        break;
      case 'table':
        check(array(block.columns, 1, 20) && block.columns.every(column => text(column, 160)), `${path}.columns`, 'expected 1–20 column labels');
        check(array(block.rows, 0, 500) && block.rows.every(row => Array.isArray(row) && row.length === block.columns.length &&
          row.every(cell => number(cell) || ['boolean', 'string'].includes(typeof cell))),
        `${path}.rows`, 'expected up to 500 scalar rows matching the columns');
        break;
      case 'line':
      case 'bar':
        validateChart(block, path);
        break;
      case 'analysis':
        check(block.emphasis === undefined || typeof block.emphasis === 'boolean',
          `${path}.emphasis`, 'expected a boolean');
        check(array(block.items, 1, 12), `${path}.items`, 'expected 1–12 analysis items');
        block.items.forEach((item, index) => {
          const itemPath = `${path}.items[${index}]`;
          check(object(item) && text(item.heading, 160), `${itemPath}.heading`, 'expected a heading');
          check(text(item.body, 4000), `${itemPath}.body`, 'expected analysis text');
          check(item.evidence === undefined || text(item.evidence, 2000), `${itemPath}.evidence`, 'expected evidence text');
        });
        break;
      case 'text':
        check(text(block.body, 12000), `${path}.body`, 'expected text (1–12000 characters)');
        break;
      default:
        throw new InputError(400, `${path}.type: expected metrics, table, line, bar, analysis or text`);
    }
  });
}

export function canonicalJSON(value) {
  return JSON.stringify(value, (_key, item) => object(item)
    ? Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]]))
    : item);
}

export function compare(baseline, target) {
  const metrics = report => report.blocks.filter(block => block.type === 'metrics').flatMap(block => block.items);
  const reference = new Map(metrics(baseline).map(metric => [metric.key, metric]));
  return metrics(target).flatMap(metric => {
    const previous = reference.get(metric.key);
    if (!previous || previous.unit !== metric.unit) return [];
    return [{ key: metric.key, label: metric.label, unit: metric.unit, baseline: previous.value, target: metric.value,
      delta: previous.value === null || metric.value === null ? null : metric.value - previous.value }];
  });
}
