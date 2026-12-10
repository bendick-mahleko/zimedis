import { performance } from 'node:perf_hooks';

const origin = new URL(process.argv[2] || 'http://localhost:8080');
const requests = Number(process.argv[3] || 20);
if (!Number.isInteger(requests) || requests < 1 || requests > 100) {
  throw new Error('Choose between 1 and 100 requests for this smoke check.');
}

for (const path of ['/actuator/health/readiness', '/api/v1/search?limit=1']) {
  const response = await fetch(new URL(path, origin), { signal: AbortSignal.timeout(6000) });
  if (!response.ok) throw new Error(`${path} returned ${response.status}`);
  await response.arrayBuffer();
}

const results = [];
for (let i = 0; i < requests; i++) {
  const start = performance.now();
  const response = await fetch(new URL('/api/v1/search?limit=20', origin), { signal: AbortSignal.timeout(6000) });
  if (!response.ok) throw new Error(`Search returned ${response.status}`);
  await response.arrayBuffer();
  results.push(performance.now() - start);
  await new Promise(resolve => setTimeout(resolve, 100));
}
results.sort((a, b) => a - b);
const p95 = results[Math.ceil(results.length * 0.95) - 1];
console.log(`${requests} search responses, p95 ${p95.toFixed(1)} ms`);
if (p95 > 2000) process.exitCode = 1;
