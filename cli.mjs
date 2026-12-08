import { readFile } from 'node:fs/promises';

const [command, ...args] = process.argv.slice(2);
const origin = `http://127.0.0.1:${Number(process.env.METRICFOLIO_PORT ?? 4732)}`;
const reports = '/api/v1/reports';

async function request(path, options) {
  const response = await fetch(origin + path, { signal: AbortSignal.timeout(10000), ...options });
  const body = await response.json();
  if (!response.ok) throw new Error(`HTTP ${response.status} · ${body.error}`);
  console.log(JSON.stringify(body, null, 2));
}

try {
  if (command === 'submit' && args.length) {
    for (const file of args) {
      await request(reports, {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: await readFile(file)
      });
    }
  } else if (command === 'list' && args.length === 0) {
    await request(reports);
  } else if (command === 'show' && args.length === 1) {
    await request(`${reports}/${encodeURIComponent(args[0])}`);
  } else if (command === 'compare' && args.length === 2) {
    await request(`/api/v1/compare?${new URLSearchParams({ baseline: args[0], target: args[1] })}`);
  } else {
    throw new Error('Usage: node cli.mjs submit <file> [more files] | list | show <id> | compare <baseline> <target>');
  }
} catch (error) {
  console.error(error.cause?.code === 'ECONNREFUSED' ? `Start Metricfolio first: ${origin}` : error.message);
  process.exitCode = 1;
}
