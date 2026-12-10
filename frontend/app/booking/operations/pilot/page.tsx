import Link from 'next/link';
import { redirect } from 'next/navigation';
import type { ReactNode } from 'react';
import { identifier, Params, value } from '../../../discovery';
import { api } from '../../api';
import { BookingNav, Notice, SignIn } from '../../components';

type Capabilities = { booking: boolean; onboarding: boolean; maps: boolean; messaging: boolean; messagesPerDay: number };
type Check = { code: string; passed: boolean; evidence: string | null };
type Incident = { id: string; summary: string; owner: string; due_on: string; status: string; disposition: string | null };
type Review = { local_day: string; data_accuracy: string; search_and_booking: string; delivery_and_support: string; incidents_and_feedback: string };
type Dashboard = {
  writable: boolean; authority: boolean; release: { phase: string; revision: number; capabilities: Capabilities };
  checks: Check[]; incidents: Incident[]; reviews: Review[];
  decisions: { action: string; target: string; evidence: string; occurred_at: string }[];
  metrics: Record<string, number>;
};
type Facility = { id: string; name: string; province_name: string; locality_name: string; application: string; approved: boolean };
type Cohort = { facilities: Facility[]; more: boolean; offerings: { id: string; service_name: string; facility_name: string; approved: boolean }[];
  approvals: { id: string; name: string }[] };

const route = '/booking/operations/pilot';
const fields = [
  ['dataAccuracy', 'Data accuracy and freshness'], ['searchAndBooking', 'Search failures and booking confirmation'],
  ['deliveryAndSupport', 'Notification delivery and provider support'], ['incidentsAndFeedback', 'Incidents and usability feedback'],
] as const;
const flags = [
  ['booking', 'Allow requests in the open pilot'], ['onboarding', 'Accept provider applications'],
  ['maps', 'Enable map and radius features'], ['messaging', 'Enable opt-in pilot messages'],
] as const;

async function submit(data: FormData) {
  'use server';
  const field = (name: string) => String(data.get(name) || '').trim();
  const action = field('action');
  const facility = field('facility');
  const revision = Number(field('revision'));
  if (!Number.isSafeInteger(revision) || revision < 0 || !action || !field('evidence')) redirect(route + '?notice=input');
  const result = await api('/api/v1/pilot/command', {
    action, revision, target: field('target'), evidence: field('evidence'),
    passed: action === 'REVIEW_CHECK' ? field('passed') === 'true' : null,
    owner: action === 'REPORT_INCIDENT' ? field('owner') : null, dueOn: field('dueOn') || null,
    capabilities: action === 'CONFIGURE' ? {
      ...Object.fromEntries(flags.map(([key]) => [key, data.has(key)])), messagesPerDay: Number(field('messagesPerDay')),
    } : null,
    review: action === 'DAILY_REVIEW' ? Object.fromEntries(fields.map(([key]) => [key, field(key)])) : null,
  });
  const notice = ({ 204: 'updated', 400: 'input', 401: 'login', 403: 'forbidden', 409: 'pilotConflict' } as Record<number, string>)[result.status] || 'unavailable';
  redirect(`${route}?notice=${notice}${identifier.test(facility) ? `&facility=${facility}` : ''}`);
}

function Decision({ revision, action, target, label, facility, children }: {
  revision: number; action: string; target?: string; label: string; facility?: string; children?: ReactNode;
}) {
  return <form action={submit}>
    <input type="hidden" name="revision" value={revision} /><input type="hidden" name="action" value={action} />
    {target && <input type="hidden" name="target" value={target} />}
    {facility && <input type="hidden" name="facility" value={facility} />}
    {children}
    <label>Evidence or decision reference <input name="evidence" required maxLength={240} /></label>
    <button>{label}</button>
  </form>;
}

export default async function PilotOperations({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const result = await api<Dashboard>('/api/v1/pilot/operations');
  const pilot = result.data;
  const requestedFacility = value(params, 'facility');
  const facility = identifier.test(requestedFacility) ? requestedFacility : undefined;
  const page = /^\d{1,4}$/.test(value(params, 'page')) ? Number(value(params, 'page')) : 0;
  const cohort = pilot ? (await api<Cohort>(`/api/v1/pilot/cohort?page=${page}${facility ? `&facility=${facility}` : ''}`)).data : undefined;
  const phase = pilot?.release.phase;
  const revision = pilot?.release.revision ?? 0;
  const notice = value(params, 'notice');
  const active = phase === 'OPEN' || phase === 'PREVIEW';
  return <main id="main">
    <BookingNav signedIn={result.status !== 401} /><div className="actions">
      <Link href="/booking/operations">Operations</Link><Link href="/booking/operations/learning">Pilot measurement and iteration</Link>
    </div>
    <h1>Pilot release</h1>
    {notice === 'pilotConflict' ? <p className="card" role="status">Decision blocked. Check the current phase,
      readiness evidence, cohort approvals, daily review and open incidents before retrying.</p>
      : notice === 'updated' ? <p role="status">Pilot operation recorded.</p> : <Notice notice={notice} />}
    {result.status === 401 || result.status === 403 ? <SignIn next={route} provider /> : !pilot ? <Notice notice="unavailable" /> : <>
      <p>Current phase: {phase?.toLowerCase()}. <Link href="/status">Public service status</Link></p>
      <section className="card">
        <h2>Release decisions</h2>
        {pilot.writable && active && <Decision revision={revision} action="PAUSE" label="Pause pilot" />}
        {pilot.authority && (phase === 'PREPARATION' || phase === 'PAUSED') &&
          <Decision revision={revision} action="START_PREVIEW" label="Start read-only preview" />}
        {pilot.authority && phase === 'PREVIEW' && <Decision revision={revision} action="OPEN_REQUESTS" label="Open pilot requests" />}
        {pilot.authority && phase === 'OPEN' && <Decision revision={revision} action="CONTINUE" label="Approve pilot continuation" />}
        {!pilot.authority && <p>Decisions to preview, open or continue require the release authority.</p>}
      </section>
      {pilot.authority && <section className="card">
        <h2>Pilot capabilities</h2>
        <Decision revision={revision} action="CONFIGURE" label="Save capabilities">
          {flags.map(([key, title]) => <label className="check" key={key}>
            <input name={key} type="checkbox" defaultChecked={pilot.release.capabilities[key]} /> {title}</label>)}
          <label>Maximum daily message attempts
            <input name="messagesPerDay" type="number" min="0" max="5000" required defaultValue={pilot.release.capabilities.messagesPerDay} />
          </label>
        </Decision>
      </section>}
      <h2>Readiness evidence</h2>
      <div className="cards">{pilot.checks.map(check => <article className="card" key={check.code}>
        <h3>{check.code.replaceAll('_', ' ').toLowerCase()}</h3>
        <p>{check.passed ? 'Accepted' : 'Open'}{check.evidence && ` · ${check.evidence}`}</p>
        {pilot.authority && <Decision revision={revision} action="REVIEW_CHECK" target={check.code} label="Record check">
          <label>Result <select name="passed" defaultValue={String(check.passed)}>
            <option value="false">Open or failed</option><option value="true">Accepted</option></select></label>
        </Decision>}
      </article>)}</div>
      <h2>Provider and listing cohort</h2>
      {cohort ? <>
        <div className="cards">{cohort.facilities.map(item => <article className="card" key={item.id}>
          <h3>{item.name}</h3><p>{item.locality_name}, {item.province_name} · {item.approved ? 'Approved' : 'Needs approval'}</p>
          <p>Application: {item.application.toLowerCase()}</p>
          <Link href={`${route}?facility=${item.id}&page=${page}#pilot-offerings`}>Review published listings</Link>
          {pilot.authority && !item.approved && <Decision revision={revision} action="APPROVE_FACILITY" target={item.id} label="Approve facility" />}
          {pilot.writable && item.application === 'PENDING' &&
            <Decision revision={revision} action="REJECT_APPLICATION" target={item.id} label="Reject application" />}
        </article>)}</div>
        {!cohort.facilities.length && <p>No eligible facilities on this page.</p>}
        <nav className="actions" aria-label="Facility pages">
          {page > 0 && <Link href={`${route}?page=${page - 1}`}>Previous facilities</Link>}
          {cohort.more && <Link href={`${route}?page=${page + 1}`}>Next facilities</Link>}
        </nav>
        <section id="pilot-offerings"><h3>Listings for selected facility</h3>
          {!facility ? <p>Choose an eligible facility above.</p> : !cohort.offerings.length && <p>No published listings found.</p>}
          <div className="cards">{cohort.offerings.map(item => <article className="card" key={item.id}>
            <h4>{item.service_name} at {item.facility_name}</h4>
            <p>{item.approved ? 'Current snapshot approved' : 'Current snapshot needs approval'}</p>
            {pilot.authority && !item.approved && <Decision revision={revision} action="APPROVE_OFFERING"
              target={item.id} label="Approve listing snapshot" facility={facility} />}
            {pilot.writable && item.approved && <Decision revision={revision} action="REVOKE_OFFERING"
              target={item.id} label="Withdraw approval" facility={facility} />}
          </article>)}</div>
        </section>
        {pilot.writable && <details><summary>Withdraw a facility approval</summary>
          {cohort.approvals.map(item => <div key={item.id}><p>{item.name}</p>
            <Decision revision={revision} action="REVOKE_FACILITY" target={item.id} label="Withdraw facility approval" /></div>)}
        </details>}
      </> : <Notice notice="unavailable" />}
      <h2>Daily launch review</h2>
      <dl className="cards">{Object.entries(pilot.metrics).map(([key, metric]) =>
        <div className="card" key={key}><dt>{key.replaceAll('_', ' ')}</dt><dd>{metric}</dd></div>)}</dl>
      {pilot.writable && phase !== 'PREPARATION' && <div className="card">
        <Decision revision={revision} action="DAILY_REVIEW" label="Save today’s review">
          {fields.map(([name, title]) => <label key={name}>{title}<input name={name} required maxLength={600} /></label>)}
        </Decision>
      </div>}
      {pilot.reviews.map(review => <details key={review.local_day}><summary>{review.local_day} review</summary>
        <ul><li>{review.data_accuracy}</li><li>{review.search_and_booking}</li><li>{review.delivery_and_support}</li>
          <li>{review.incidents_and_feedback}</li></ul></details>)}
      <h2>Incidents</h2>
      {pilot.writable && <div className="card"><Decision revision={revision} action="REPORT_INCIDENT" label="Record incident">
        <label>Summary <input name="target" required maxLength={180} /></label>
        <label>Owner <input name="owner" required maxLength={120} /></label>
        <label>Due date in Zimbabwe <input name="dueOn" type="date" required /></label>
      </Decision></div>}
      <div className="cards">{pilot.incidents.map(item => <article className="card" key={item.id}>
        <h3>{item.summary}</h3><p>{item.status} · {item.owner} · due {item.due_on}</p>
        {item.disposition && <p>{item.disposition}</p>}
        {pilot.authority && item.status === 'OPEN' && <Decision revision={revision} action="ACCEPT_INCIDENT" target={item.id} label="Accept until due date" />}
        {pilot.writable && item.status !== 'RESOLVED' && <Decision revision={revision} action="RESOLVE_INCIDENT" target={item.id} label="Resolve incident" />}
      </article>)}</div>
      <h2>Recent decisions</h2>
      <ul>{pilot.decisions.map((decision, index) => <li key={index}>{decision.action.replaceAll('_', ' ').toLowerCase()}
        {' · '}{decision.target}{' · '}{decision.evidence}</li>)}</ul>
    </>}
  </main>;
}
