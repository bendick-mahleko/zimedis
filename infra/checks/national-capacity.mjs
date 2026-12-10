import { performance } from 'node:perf_hooks';
import { setTimeout as sleep } from 'node:timers/promises';

const [originValue = 'http://127.0.0.1:8080', usersValue = '20', rateValue = '10', durationValue = '30'] = process.argv.slice(2);
const origin = new URL(originValue);
if (!['localhost', '127.0.0.1', '[::1]'].includes(origin.hostname) || !['http:', 'https:'].includes(origin.protocol)
  || origin.username || origin.password || origin.pathname !== '/' || origin.search || origin.hash) {
  throw new Error('Use an isolated local test origin or an authorised staging tunnel bound to loopback.');
}

function integer(value, minimum, maximum, name) {
  const parsed = Number(value);
  if (!Number.isInteger(parsed) || parsed < minimum || parsed > maximum) throw new Error(`Invalid ${name}`);
  return parsed;
}

const users = integer(usersValue, 1, 2000, 'session count');
const offeredRate = integer(rateValue, 1, 350, 'offered search rate');
const duration = integer(durationValue, 5, 7200, 'duration');
const readiness = await fetch(new URL('/actuator/health/readiness', origin), { signal: AbortSignal.timeout(6000), redirect: 'error' });
await readiness.arrayBuffer();
if (!readiness.ok) throw new Error(`Readiness returned HTTP ${readiness.status}`);

const queries = ['', '?q=consultation', '?province=Harare', '?province=Masvingo', '?province=Midlands'];
const offerings = (process.env.ZIMEDIS_CAPACITY_OFFERINGS ?? '').split(',').filter(Boolean);
if (offerings.length !== 0 && (offerings.length !== 2 || !offerings.every(id => /^[\da-f-]{36}$/i.test(id)))) {
  throw new Error('Provide exactly two known synthetic offering references for optional detail and comparison traffic.');
}
// Warm each search shape before measuring offered load.
for (const query of queries) {
  const response = await fetch(new URL(`/api/v1/search${query}`, origin), { signal: AbortSignal.timeout(6000), redirect: 'error' });
  const page = await response.json();
  if (!response.ok || !Array.isArray(page.results) || !page.results.length) throw new Error(`No synthetic results for ${query || 'unfiltered search'}`);
}

const histograms = { search: [], profile: [], comparison: [] };
const failures = { search: 0, profile: 0, comparison: 0 };
const failureReasons = {};
const pending = new Set();
const activeUsers = new Set();
let peak = 0;
let launched = 0;
let droppedSearches = 0;
const started = performance.now();
const deadline = started + duration * 1000;

function failure(kind, reason) {
  failures[kind]++;
  const key = `${kind}:${reason}`;
  failureReasons[key] = (failureReasons[key] ?? 0) + 1;
}

async function request(kind, path, init) {
  const start = performance.now();
  try {
    const response = await fetch(new URL(path, origin), { ...init, signal: AbortSignal.timeout(6000), redirect: 'error' });
    await response.arrayBuffer();
    if (!response.ok) {
      failure(kind, `HTTP_${response.status}`);
      return;
    }
    histograms[kind].push(performance.now() - start);
  } catch (error) {
    failure(kind, error.name === 'TimeoutError' ? 'TIMEOUT' : 'CONNECTION');
  }
}

function enqueue(kind, path, init) {
  const job = request(kind, path, init);
  pending.add(job);
  peak = Math.max(peak, pending.size);
  void job.finally(() => pending.delete(job));
}

while (performance.now() < deadline) {
  const expected = Math.min(offeredRate * duration, Math.floor((performance.now() - started) * offeredRate / 1000));
  while (launched < expected) {
    const next = launched++;
    if (pending.size >= users) { droppedSearches++; continue; }
    const user = next % users;
    activeUsers.add(user);
    enqueue('search', `/api/v1/search${queries[user % queries.length]}`);
    if (offerings.length && next % 12 === 0 && pending.size < users) enqueue('profile', `/api/v1/service-offerings/${offerings[0]}`);
    if (offerings.length && next % 24 === 0 && pending.size < users) enqueue('comparison', '/api/v1/comparisons', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ offeringIds: offerings }),
    });
  }
  await sleep(20);
}
await Promise.all(pending);

function result(kind) {
  const latencies = histograms[kind].sort((a, b) => a - b);
  return { responses: latencies.length, failures: failures[kind],
    p95Ms: latencies.length ? Math.ceil(latencies[Math.ceil(latencies.length * 0.95) - 1]) : null };
}

const search = result('search');
const attempts = search.responses + search.failures + droppedSearches;
const report = {
  measuredAt: new Date().toISOString(), durationSeconds: duration, offeredSearchRps: offeredRate,
  activeSimulatedSessions: activeUsers.size, peakRequestsInFlight: peak, droppedSearches,
  searchRps: Number((search.responses / duration).toFixed(2)),
  searchErrorBasisPoints: attempts ? Math.ceil((search.failures + droppedSearches) * 10000 / attempts) : 10000,
  search, profile: result('profile'), comparison: result('comparison'), failureReasons,
};
console.log(JSON.stringify(report, null, 2));
if (report.searchErrorBasisPoints > 10 || search.p95Ms === null || search.p95Ms > 2000
  || failures.profile > 0 || failures.comparison > 0) process.exitCode = 1;
