const palette = ['#174bd5', '#ac3e17', '#067a63', '#7639b6', '#895605', '#006c92'];
const dashes = [[], [7, 4], [3, 4], [9, 3, 2, 3], [12, 4], [5, 3, 2, 3]];
const compact = new Intl.NumberFormat('ko-KR', { notation: 'compact', maximumSignificantDigits: 3 });

export function chartSeries(block) {
  if (block.points !== undefined) {
    return {
      labels: block.points.map(point => point.label),
      series: [{ label: block.unit || '값', values: block.points.map(point => point.value) }]
    };
  }
  return { labels: block.labels, series: block.series };
}

function part(tag, className, text) {
  const element = document.createElement(tag);
  element.className = className;
  if (text !== undefined) element.textContent = text;
  return element;
}

function bounds(series) {
  const values = series.flatMap(item => item.values).filter(value => value !== null);
  if (!values.length) return null;
  const min = Math.min(0, ...values);
  const max = Math.max(0, ...values);
  return { min, max: min === max ? 1 : max };
}

function barPlot(labels, series, range, measure) {
  const plot = part('div', 'bar-plot');
  const { min, max } = range;
  const percent = value => (value - min) / (max - min) * 100;
  const origin = percent(0);
  plot.style.setProperty('--origin', `${origin}%`);
  labels.forEach((label, category) => {
    const group = part('div', 'bar-group');
    const rows = part('div', 'bar-rows');
    series.forEach((item, index) => {
      const value = item.values[category];
      const row = part('div', 'bar-row');
      const track = part('div', 'bar-track');
      if (value !== null) {
        const fill = part('span', 'bar-fill');
        const edge = percent(value);
        fill.style.setProperty('--start', `${Math.min(edge, origin)}%`);
        fill.style.setProperty('--extent', `${Math.abs(edge - origin)}%`);
        fill.style.setProperty('--ink', palette[index]);
        if (value === 0) fill.classList.add('zero');
        track.append(fill);
      }
      row.append(track, part('span', 'bar-value', measure(value)));
      rows.append(row);
    });
    group.append(part('div', 'bar-label', label), rows);
    plot.append(group);
  });
  return plot;
}

function linePlot(labels, series, range, format) {
  const canvas = part('canvas', 'line-plot');
  const height = 244;
  const context = canvas.getContext('2d');
  const observer = new ResizeObserver(() => {
    const width = canvas.clientWidth;
    if (width < 80 || !context) return;
    const density = window.devicePixelRatio || 1;
    canvas.width = Math.round(width * density);
    canvas.height = Math.round(height * density);
    context.scale(density, density);
    context.font = '12px "Segoe UI", system-ui, sans-serif';
    context.lineWidth = 1;
    const { min, max } = range;
    const y = value => 20 + (max - value) / (max - min) * (height - 64);
    const ticks = Array.from({ length: 5 }, (_, index) => min + (max - min) * index / 4);
    const tickLabels = ticks.map(value => {
      const label = format(value);
      return context.measureText(label).width > width * 0.19 ? compact.format(value) : label;
    });
    const left = Math.ceil(Math.max(...tickLabels.map(label => context.measureText(label).width))) + 11;
    const right = width - 18;
    const x = index => labels.length === 1 ? (left + right) / 2 : left + index / (labels.length - 1) * (right - left);

    context.fillStyle = '#4e4e4e';
    context.textAlign = 'right';
    ticks.forEach((tick, index) => {
      context.strokeStyle = tick === 0 ? '#9e9e9e' : '#e6e6e6';
      context.beginPath();
      context.moveTo(left, y(tick));
      context.lineTo(right, y(tick));
      context.stroke();
      context.fillText(tickLabels[index], left - 8, y(tick) + 4);
    });

    const step = Math.max(1, Math.ceil((labels.length - 1) / Math.max(1, Math.floor((right - left) / 90))));
    const visibleLabels = labels.map((_label, index) => index).filter(index =>
      index === labels.length - 1 || (index % step === 0 && index <= labels.length - 1 - step / 2));
    const available = Math.max(30, Math.min(100, (right - left) * step / Math.max(1, labels.length - 1) - 8));
    context.textAlign = 'center';
    for (const index of visibleLabels) {
      let label = labels[index];
      while (label.length > 1 && context.measureText(label + '…').width > available) label = label.slice(0, -1);
      const labelX = Math.max(available / 2, Math.min(width - available / 2, x(index)));
      context.fillText(label === labels[index] ? label : label + '…', labelX, height - 20);
    }

    series.forEach((item, index) => {
      context.strokeStyle = palette[index];
      context.fillStyle = palette[index];
      context.lineWidth = 2;
      context.setLineDash(dashes[index]);
      context.beginPath();
      let hasPrevious = false;
      item.values.forEach((value, point) => {
        if (value === null) {
          hasPrevious = false;
          return;
        }
        if (hasPrevious) context.lineTo(x(point), y(value));
        else context.moveTo(x(point), y(value));
        hasPrevious = true;
      });
      context.stroke();
      context.setLineDash([]);
      item.values.forEach((value, point) => {
        if (value === null) return;
        context.beginPath();
        if (index % 2 === 0) context.arc(x(point), y(value), 3.5, 0, Math.PI * 2);
        else context.rect(x(point) - 3.25, y(value) - 3.25, 6.5, 6.5);
        context.fill();
      });
    });
  });
  observer.observe(canvas);
  return canvas;
}

export function renderPlot(type, labels, series, format, measure) {
  const group = part('div', 'plot');
  const range = bounds(series);
  if (!range) return part('p', 'copy', '표시할 측정값이 없습니다.');
  group.setAttribute('aria-hidden', 'true');
  if (series.length > 1) {
    const legend = part('ul', 'legend');
    series.forEach((item, index) => {
      const entry = part('li', '');
      const swatch = part('span', `swatch ${type === 'line' && index % 2 ? 'square' : ''}`);
      swatch.style.setProperty('--ink', palette[index]);
      entry.append(swatch, document.createTextNode(item.label));
      legend.append(entry);
    });
    group.append(legend);
  }
  group.append(type === 'bar' ? barPlot(labels, series, range, measure) : linePlot(labels, series, range, format));
  return group;
}
