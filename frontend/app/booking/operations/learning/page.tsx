import Link from 'next/link';
import { redirect } from 'next/navigation';
import type { ReactNode } from 'react';
import { identifier, Params, value } from '../../../discovery';
import { api } from '../../api';
import { BookingNav, Notice, SignIn } from '../../components';

const route = '/booking/operations/learning';
const isoDate = /^\d{4}-\d{2}-\d{2}$/;
const categories = ['ONBOARDING','SEARCH','DATA_QUALITY','PROVIDER_OPERATIONS','ACCESSIBILITY','CONNECTIVITY','SUPPORT','RANKING'];
const assuranceFields = {
  securityReview: 'Security review', privacyReview: 'Privacy review', restoreExercise: 'Restore drill',
  riskRegister: 'Risk register', dpia: 'DPIA', threatModel: 'Threat model', procedures: 'Operating procedures',
};
type Row = Record<string, string | number | boolean | null>;
type Period = { start: string; end: string; prior: string; days: number };
type Dashboard = {
  writable: boolean; tuningAuthority: boolean; reviewRole: 'BUSINESS' | 'PRODUCT' | null; period: Period;
  metrics: Record<string, number | null>; feedback: Row[]; observations: Row[]; improvements: Row[];
  assurance: Row[]; decisions: Row[]; rankingVersions: Row[]; services: Row[];
};

const metricLabels: Record<string, string> = {
  eligible_listings: 'Eligible listings now', current_registration_checks: 'Current registration checks',
  listings_without_price: 'Listings without a published price', listings_without_aid: 'Listings without published medical aid',
  listings_without_coordinates: 'Listings without coordinates', measured_searches: 'Measured searches', empty_searches: 'Searches with no results',
  searches_opening_profile: 'Searches that led to a profile', booking_requests: 'New requests', confirmed_requests: 'Confirmed requests',
  responded_requests: 'Requests with a provider response', average_provider_response_minutes: 'Mean time to first provider response (min)',
  cancellations: 'Cancellations', no_shows: 'No-shows', completed: 'Completed appointments', prior_period_patients: 'Patients in the prior period',
  returning_patients: 'Prior-period patients who returned', support_contacts: 'Recorded support contacts',
  support_minutes: 'Recorded support minutes', uptime_up_samples: 'Successful availability samples',
  uptime_total_samples: 'Recorded availability samples', uptime_observed_days: 'Days with availability samples',
  support_observed_days: 'Days with support observations',
};

function pretty(value: unknown) {
  return String(value ?? '').replaceAll('_', ' ').toLowerCase();
}

function rate(numerator: number | null, denominator: number | null) {
  if (numerator === null || denominator === null || !denominator) return 'Unavailable';
  return `${(100 * numerator / denominator).toFixed(1)}%`;
}

async function submit(data: FormData) {
  'use server';
  const field = (key: string) => String(data.get(key) || '').trim();
  const action = field('action');
  const id = field('id');
  const start = field('start');
  const end = field('end');
  const query = new URLSearchParams();
  if (isoDate.test(start)) query.set('start', start);
  if (isoDate.test(end)) query.set('end', end);
  const evidence = field('evidence');
  const returnTo = (notice: string) => {
    query.set('notice', notice);
    redirect(`${route}?${query}`);
  };
  let path: string;
  let body: Record<string, unknown> = { evidence };
  switch (action) {
    case 'observation':
      path = '/observation';
      body = { evidence, day: field('day'), supportContacts: Number(field('supportContacts')),
        supportMinutes: Number(field('supportMinutes')), uptimeUp: Number(field('uptimeUp')), uptimeSamples: Number(field('uptimeSamples')) };
      break;
    case 'improvement':
      path = '/improvements';
      body = { evidence, category: field('category'), summary: field('summary'), owner: field('owner'), dueOn: field('dueOn') };
      break;
    case 'verify':
      if (!identifier.test(id)) return returnTo('input');
      path = `/improvements/${id}/verify`;
      break;
    case 'assurance':
      path = '/assurance';
      body = Object.fromEntries(Object.keys(assuranceFields).map(key => [key, field(key)]));
      break;
    case 'ranking':
      path = '/ranking';
      body = { evidence, serviceId: field('serviceId'), currency: field('currency'), feeType: field('feeType'),
        upperAmount: field('upperAmount'), improvementId: field('improvementId') };
      break;
    case 'activate':
      if (!/^1\.\d+$/.test(id)) return returnTo('input');
      path = `/ranking/${id}/activate`;
      break;
    case 'decision':
      path = '/decisions';
      body = { evidence, outcome: field('outcome'), start, end };
      break;
    case 'sign':
      if (!identifier.test(id)) return returnTo('input');
      path = `/decisions/${id}/sign`;
      break;
    default: return returnTo('input');
  }
  const result = await api('/api/v1/pilot/learning' + path, body);
  returnTo(({ 204: 'updated', 400: 'input', 401: 'login', 403: 'forbidden', 409: 'evidence' } as Record<number, string>)[result.status] || 'unavailable');
}

function Form({ action, label, period, id, children }: {
  action: string; label: string; period: Period; id?: string; children?: ReactNode;
}) {
  return <form action={submit}>
    <input type="hidden" name="action" value={action} />
    <input type="hidden" name="start" value={period.start} /><input type="hidden" name="end" value={period.end} />
    {id && <input type="hidden" name="id" value={id} />}
    {children}
    {action !== 'assurance' && <label>Evidence reference <input name="evidence" required maxLength={240} /></label>}
    <button>{label}</button>
  </form>;
}

export default async function Learning({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const query = new URLSearchParams();
  for (const key of ['start', 'end']) {
    const date = value(params, key);
    if (isoDate.test(date)) query.set(key, date);
  }
  const response = await api<Dashboard>(`/api/v1/pilot/learning/dashboard?${query}`);
  const data = response.data;
  const notice = value(params, 'notice');
  return <main id="main">
    <BookingNav signedIn={response.status !== 401} /><Link href="/booking/operations/pilot">Pilot release</Link>
    <h1>Pilot measurement and iteration</h1>
    {notice === 'updated' ? <p role="status">Pilot evidence recorded.</p>
      : notice === 'evidence' ? <p role="status">The record or required evidence does not meet the conditions for this action.
        For scaling, check the pilot phase, measured use, readiness, assurance and verified improvements.</p>
      : <Notice notice={notice} />}
    {response.status === 401 || response.status === 403 ? <SignIn next={route} provider />
      : response.status === 400 ? <p>Choose an interval within the past 90 days. <Link href={route}>Show the default interval</Link>.</p>
      : data ? <LearningDashboard data={data} /> : <Notice notice="unavailable" />}
  </main>;
}

function LearningDashboard({ data }: { data: Dashboard }) {
  const { period, metrics: m } = data;
  const rankingItems = data.improvements.filter(item => item.category === 'RANKING' && item.status === 'VERIFIED');
  return <>
    <form method="get" action={route} className="card">
      <div className="grid"><label>From in Zimbabwe <input type="date" name="start" defaultValue={period.start} required /></label>
        <label>Through in Zimbabwe <input type="date" name="end" defaultValue={period.end} required /></label></div>
      <button>Review period</button>
    </form>
    <h2>Directory and pilot outcomes</h2>
    <p>Directory coverage is current. Activity uses the selected period. Availability and support reflect recorded days only.</p>
    <dl className="cards">
      {[
        ['Verified listing rate', rate(m.current_registration_checks, m.eligible_listings)],
        ['Searches with no results', rate(m.empty_searches, m.measured_searches)],
        ['Search-to-profile conversion', rate(m.searches_opening_profile, m.measured_searches)],
        ['Request confirmation rate', rate(m.confirmed_requests, m.booking_requests)],
        ['Cancellation rate', rate(m.cancellations, m.booking_requests)],
        ['No-show rate among confirmed requests', rate(m.no_shows, m.confirmed_requests)],
        ['Prior-period patient retention', rate(m.returning_patients, m.prior_period_patients)],
        ['Availability across recorded samples', rate(m.uptime_up_samples, m.uptime_total_samples)],
      ].map(([label, amount]) => <div className="card" key={label}><dt>{label}</dt><dd>{amount}</dd></div>)}
    </dl>
    <details><summary>View the underlying counts</summary>
      <dl className="cards">{Object.entries(m).map(([name, count]) =>
        <div className="card" key={name}><dt>{metricLabels[name] || pretty(name)}</dt><dd>{count ?? 'Unavailable'}</dd></div>)}</dl>
    </details>
    <h2>Patient and provider feedback</h2>
    {data.feedback.length ? <ul>{data.feedback.map(row => <li key={`${row.audience}-${row.topic}-${row.experience}`}>
      {pretty(row.audience)} · {pretty(row.topic)} · {pretty(row.experience)} · {row.responses} responses
    </li>)}</ul> : <p>No feedback in this period.</p>}
    <h2>Improvements</h2>
    <p>Use findings from feedback, missing fields and provider operations to plan the next change.
      {' '}<Link href="/booking/operations?kind=corrections">Review directory corrections</Link>.</p>
    {data.writable && <details className="card"><summary>Open an improvement</summary>
      <Form action="improvement" label="Record improvement" period={period}>
        <label>Category <select name="category" required><option value="">Choose a category</option>
          {categories.map(category => <option value={category} key={category}>{pretty(category)}</option>)}</select></label>
        <label>Summary <input name="summary" maxLength={240} required /></label>
        <label>Owner <input name="owner" maxLength={240} required /></label>
        <label>Due date <input name="dueOn" type="date" required /></label>
      </Form>
    </details>}
    <div className="cards">{data.improvements.map(row => <article key={String(row.id)} className="card">
      <h3>{row.summary}</h3><p>{pretty(row.category)} · {pretty(row.status)} · {row.owner} · due {row.due_on}</p>
      <p>{row.evidence}{row.verification_evidence && ` · Verified with ${row.verification_evidence}`}</p>
      {data.writable && row.status === 'OPEN' && <Form action="verify" label="Record verification" id={String(row.id)} period={period} />}
    </article>)}</div>
    <h2>Monitoring and assurance evidence</h2>
    {data.writable && <>
      <details className="card"><summary>Record daily support and monitoring</summary>
        <Form action="observation" label="Save observation" period={period}>
          <label>Day in Zimbabwe <input name="day" type="date" defaultValue={period.end} required /></label>
          <div className="grid">
            {[['supportContacts', 'Support contacts'], ['supportMinutes', 'Support minutes'], ['uptimeUp', 'Successful samples'],
              ['uptimeSamples', 'Total samples (zero when unmeasured)']].map(([key, title]) =>
              <label key={key}>{title} <input name={key} type="number" min="0" max="2147483647" step="1" required /></label>)}
          </div>
        </Form>
      </details>
      <details className="card"><summary>Record quarterly review and restore drill</summary>
        <Form action="assurance" label="Save assurance evidence" period={period}>
          <div className="grid">{Object.entries(assuranceFields).map(([key, title]) =>
            <label key={key}>{title} reference <input name={key} maxLength={240} required /></label>)}</div>
        </Form>
      </details>
    </>}
    {data.observations.length > 0 && <details><summary>Daily observations in this period</summary>
      <ul>{data.observations.map(row => <li key={String(row.local_day)}>
        {row.local_day} · {row.support_contacts} support contacts · {row.uptime_up}/{row.uptime_samples} successful samples · {row.evidence}
      </li>)}</ul></details>}
    {data.assurance.length ? <ul>{data.assurance.map((row, index) => <li key={index}>
      {row.local_day} · security {row.security_review} · privacy {row.privacy_review} · restore {row.restore_exercise}
    </li>)}</ul> : <p>No assurance review has been recorded.</p>}
    <h2>Ranking bounds</h2>
    <p>Revisions apply to comparable prices in a selected service, currency and fee type. The other ranking rules stay the same.</p>
    {data.tuningAuthority && rankingItems.length > 0 && data.services.length > 0 &&
      <details className="card"><summary>Activate an evidence-backed price revision</summary>
        <Form action="ranking" label="Activate new revision" period={period}>
          <div className="grid">
            <label>Service <select name="serviceId" required><option value="">Choose a service</option>
              {data.services.map(row => <option value={String(row.service_id)} key={`${row.service_id}-${row.service_name}`}>{row.service_name}</option>)}</select></label>
            <label>Currency <select name="currency"><option>USD</option><option>ZWG</option></select></label>
            <label>Fee type <select name="feeType"><option value="INITIAL">Initial</option><option value="FOLLOW_UP">Follow-up</option></select></label>
            <label>Upper price bound <input name="upperAmount" type="number" min="0.0001" step="0.0001" required /></label>
            <label>Verified ranking improvement <select name="improvementId" required><option value="">Choose an improvement</option>
              {rankingItems.map(row => <option key={String(row.id)} value={String(row.id)}>{row.summary}</option>)}</select></label>
          </div>
        </Form>
      </details>}
    <div className="cards">{data.rankingVersions.map(row => <article className="card" key={String(row.version)}>
      <h3>Version {row.version}{row.active ? ' · active' : ''}</h3><p>{row.evidence}</p>
      {data.tuningAuthority && !row.active && <Form action="activate" label="Reactivate revision" id={String(row.version)} period={period} />}
    </article>)}</div>
    <h2>Scale, remediate, pause or narrow</h2>
    <p>Each decision captures the selected period's metrics and requires independent business and product sign-off.
      Use the pilot release console to apply operational changes after the decision.</p>
    {data.writable && <details className="card"><summary>Propose a decision for this period</summary>
      <Form action="decision" label="Save decision proposal" period={period}>
        <label>Outcome <select name="outcome" required><option value="">Choose an outcome</option>
          {['SCALE','REMEDIATE','PAUSE','NARROW'].map(outcome => <option value={outcome} key={outcome}>{pretty(outcome)}</option>)}</select></label>
      </Form>
    </details>}
    <div className="cards">{data.decisions.map(row => <article className="card" key={String(row.id)}>
      <h3>{pretty(row.outcome)} · {row.decided_at ? 'signed' : 'proposed'}</h3>
      <p>{row.period_start} to {row.period_end} · {row.evidence}</p>
      <p>Business {row.signed_business ? 'signed' : 'pending'} · Product {row.signed_product ? 'signed' : 'pending'}</p>
      <details><summary>Metrics saved with the proposal</summary><p className="booking-terms">{row.metrics}</p></details>
      {data.reviewRole && !row.decided_at && !(data.reviewRole === 'BUSINESS' ? row.signed_business : row.signed_product) &&
        <Form action="sign" label={`Sign as ${pretty(data.reviewRole)} owner`} id={String(row.id)} period={period} />}
    </article>)}</div>
  </>;
}
