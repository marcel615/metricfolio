import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createInterface } from 'node:readline';
import { test } from 'node:test';

const example = JSON.parse(await readFile(new URL('examples/example.json', import.meta.url)));
const data = { ...example, blocks: [example.blocks[0], {
  type: 'line', title: '일별 온도', unit: '°C', points: [
    { label: '월', value: 17 }, { label: '화', value: null }, { label: '수', value: 20 }
  ]
}] };
const endpoint = '/api/v1/reports';

async function withServer(database, run) {
  const child = spawn(process.execPath, ['server.mjs'], {
    env: { ...process.env, METRICFOLIO_PORT: '0', METRICFOLIO_DB: database },
    stdio: ['ignore', 'pipe', 'inherit']
  });
  const output = createInterface({ input: child.stdout });
  const closed = once(child, 'close');
  try {
    const line = await Promise.race([
      once(output, 'line').then(([line]) => line),
      closed.then(([code]) => { throw new Error(`Server exited at startup (${code})`); })
    ]);
    const base = line.match(/http:\/\/127\.0\.0\.1:\d+/)?.[0];
    assert.ok(base);
    await run(base);
  } finally {
    child.kill();
    await closed;
  }
}

test('submission is idempotent, invalid data is rejected, and same-series comparison survives restart', { timeout: 12000 }, async () => {
  const dir = await mkdtemp(join(tmpdir(), 'metricfolio-test-'));
  const database = join(dir, 'db.sqlite');
  const submit = (base, body) => fetch(base + endpoint, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body)
  });
  const target = { ...data, id: 'target', blocks: [{
    type: 'metrics', title: '다음 회차', items: [
      { key: 'mean', label: '평균 온도', value: 21, unit: '°C' },
      { key: 'observations', label: '관측 수', value: null, unit: '회' }
    ]
  }] };
  try {
    await withServer(database, async base => {
      const responses = await Promise.all([submit(base, data), submit(base, data)]);
      assert.deepEqual(responses.map(response => response.status).sort(), [200, 201]);
      assert.equal((await submit(base, { ...data, title: '다른 제목' })).status, 409);
      assert.equal((await submit(base, target)).status, 201);
      assert.equal((await submit(base, { ...target, id: 'other', series: 'other-series' })).status, 201);
      const invalid = await submit(base, { ...data, id: 'invalid', blocks: [{
        type: 'table', title: '표', columns: ['A'], rows: [[1, 2]]
      }] });
      assert.equal(invalid.status, 400);
      assert.equal((await fetch(base + endpoint + '/invalid')).status, 404);
    });
    await withServer(database, async base => {
      const list = await (await fetch(base + endpoint)).json();
      assert.equal(list.length, 3);
      const { createdAt, ...saved } = await (await fetch(base + endpoint + '/' + data.id)).json();
      assert.ok(Date.parse(createdAt));
      assert.deepEqual(saved, data);
      const compare = id => fetch(base + '/api/v1/compare?target=' + id + '&baseline=' + data.id);
      const result = await compare('target');
      assert.equal(result.status, 200);
      assert.deepEqual((await result.json()).metrics, [
        { key: 'mean', label: '평균 온도', unit: '°C', baseline: 19.5, target: 21, delta: 1.5 },
        { key: 'observations', label: '관측 수', unit: '회', baseline: 3, target: null, delta: null }
      ]);
      assert.equal((await compare('other')).status, 400);
    });
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test('analysis and multi-series data round-trip alongside legacy charts', { timeout: 12000 }, async () => {
  const dir = await mkdtemp(join(tmpdir(), 'metricfolio-test-'));
  const database = join(dir, 'db.sqlite');
  const updated = { ...example, id: 'with-analysis' };
  const [metrics, analysis, line] = updated.blocks;
  const invalidBlocks = [
    [{ ...line, series: [{ label: 'mismatch', values: [1] }] }, /series\[0\]\.values/],
    [{ ...line, series: [...line.series, line.series[0]] }, /series\[2\]\.label/],
    [{ ...analysis, items: [{ heading: '결론', body: ' ', evidence: '참고' }] }, /items\[0\]\.body/]
  ];
  try {
    await withServer(database, async base => {
      const submit = report => fetch(base + endpoint, {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(report)
      });
      assert.equal((await submit(data)).status, 201);
      assert.equal((await submit(updated)).status, 201);
      for (const [block, error] of invalidBlocks) {
        const response = await submit({ ...updated, id: 'invalid', blocks: [block] });
        assert.equal(response.status, 400);
        assert.match((await response.json()).error, error);
      }
      const response = await fetch(base + endpoint + '/with-analysis');
      assert.equal(response.status, 200);
      assert.deepEqual((await response.json()).blocks, updated.blocks);
      const comparison = await fetch(base + '/api/v1/compare?baseline=' + data.id + '&target=with-analysis');
      assert.equal(comparison.status, 200);
      const { metrics: deltas } = await comparison.json();
      assert.deepEqual(deltas.map(item => item.key), metrics.items.map(item => item.key));
      assert.ok(deltas.every(item => item.delta === 0));
    });
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});
