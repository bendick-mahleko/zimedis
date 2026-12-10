import Link from 'next/link';
import { redirect } from 'next/navigation';
import { identifier, type Params, value } from '../../../discovery';
import { api, timeLabel } from '../../api';
import { BookingNav, SignIn, statusLabel } from '../../components';

type Province = {
  code: string; name: string; state: string; province_id: string | null; minimum_listings: number | null;
  minimum_districts: number | null; verification_owner: string | null; support_owner: string | null;
  readiness_reference: string | null; partner_reference: string | null; listings: number | null;
  districts: number | null; public: boolean; scale_ready: boolean;
};
type Evidence = { id: string; environment: string; evidence: string; accepted: boolean };
type Source = { source_id: string; name: string; rollout_code: string; contract_version: string;
  last_received_at: string | null; pending_batches: number; status: string };
type Batch = { id: string; external_reference: string; rollout_code: string; status: string; fetched_at: string };
type Row = { id: string; name: string; locality: string; external_id: string; status: string; locality_id: string | null;
  existing_facility_id: string | null; evidence: string | null };
type Draft = { id: string; name: string; locality: string; status: string };
const base = '/api/v1/national/operations';
const route = '/booking/operations/national';
const statuses: Record<string,string> = {
  saved: 'Decision recorded.',
  forbidden: 'This action requires an authorised staff role and MFA.',
  conflict: 'The current approval, evidence or record state does not allow this action.',
  input: 'Check the submitted references and values.',
  unavailable: 'National operations are currently unavailable.',
};

async function submit(kind: string, key: string, form: FormData) {
  'use server';
  const field = (name: string) => String(form.get(name) ?? '').trim();
  const number = (name: string) => field(name) ? Number(field(name)) : null;
  const uuid = (name: string) => field(name) || null;
  const evidence = field('evidence');
  let endpoint = '';
  let body: unknown;
  let destination = route;
  if (/^[A-Z]{3}$/.test(key) && ['configure','decision'].includes(kind)) {
    endpoint = `/provinces/${key}/${kind}`;
    destination += `?province=${key}`;
    body = kind === 'configure'
      ? { provinceId: uuid('provinceId'), minimumListings: number('minimumListings'), minimumDistricts: number('minimumDistricts'),
        verificationOwner: field('verificationOwner'), supportOwner: field('supportOwner'),
        readinessReference: field('readinessReference'), partnerReference: field('partnerReference') }
      : { action: field('action'), capacityId: uuid('capacityId'), recoveryId: uuid('recoveryId'), evidence };
  }
  if (identifier.test(key) && ['review','reconcile'].includes(kind)) {
    const row = field('row');
    destination += `?batch=${key}`;
    if (kind === 'reconcile') { endpoint = `/batches/${key}/reconcile`; body = { evidence }; }
    if (kind === 'review' && identifier.test(row)) {
      endpoint = `/batches/${key}/rows/${row}`;
      body = { accepted: field('action') === 'ACCEPT', localityId: uuid('localityId'), existingFacilityId: uuid('existingFacilityId'),
        facilityType: field('facilityType'), ownership: field('ownership'), evidence };
    }
  }
  if (identifier.test(key) && kind === 'offering') {
    endpoint = `/facilities/${key}/offerings`;
    body = { serviceId: uuid('serviceId'), bookingMode: field('bookingMode'), bookingTerms: field('bookingTerms'),
      publicAddress: field('publicAddress'), publicContact: field('publicContact'), evidence };
  }
  const result = endpoint ? await api(`${base}${endpoint}`, body) : { status: 400 };
  const notice = result.status < 300 ? 'saved' : result.status === 401 || result.status === 403 ? 'forbidden'
    : result.status === 409 ? 'conflict' : result.status < 500 ? 'input' : 'unavailable';
  redirect(`${destination}${destination.includes('?') ? '&' : '?'}notice=${notice}`);
}

export default async function NationalOperations({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const requested = value(params,'province');
  const batch = value(params,'batch');
  const after = value(params,'after');
  const board = await api<Province[]>(`${base}/provinces`);
  const area = board.data?.find(row => row.code === requested);
  const [results,sources,batches,rows,facilities] = board.data ? await Promise.all([
    api<{ capacity: Evidence[]; recovery: Evidence[] }>(`${base}/evidence`),
    api<Source[]>(`${base}/sources`), api<Batch[]>(`${base}/batches`),
    identifier.test(batch) ? api<Row[]>(`${base}/batches/${batch}`) : null,
    area ? api<Draft[]>(`${base}/facilities?province=${area.code}${identifier.test(after) ? `&after=${after}` : ''}`) : null,
  ]) : [];
  const notice = value(params,'notice');
  return <main id="main">
    <BookingNav signedIn={board.status !== 401} />
    <Link href="/booking/operations">Operations</Link>
    <h1>National rollout</h1>
    {Object.hasOwn(statuses,notice) && <p role="status" className="card">{statuses[notice]}</p>}
    {board.status === 401 || board.status === 403 ? <p><SignIn next={route} provider /></p>
      : !board.data && <p>Rollout records are temporarily unavailable.</p>}
    {board.data && <>
      <p>National scale decision {board.data[0]?.scale_ready ? 'current' : 'required'}</p>
      <nav className="actions" aria-label="Provinces">{board.data.map(province => <Link key={province.code}
        aria-current={area?.code === province.code ? 'page' : undefined} href={`?province=${province.code}`}>
        {province.name} · {province.public ? 'Public' : statusLabel(province.state)}
      </Link>)}</nav>
    </>}
    {area && <section>
      <h2>{area.name}</h2>
      <p>{area.listings ?? 0} / {area.minimum_listings ?? '—'} verified listings · {area.districts ?? 0} / {area.minimum_districts ?? '—'} covered districts</p>
      {area.state === 'OPEN' && !area.public && <p role="status">Publication is suspended until current evidence and coverage pass.</p>}
      <details className="card">
        <summary>Configure province readiness</summary>
        <form action={submit.bind(null,'configure',area.code)}>
          <label>Verified province reference<input name="provinceId" defaultValue={area.province_id ?? ''} required /></label>
          <label>Minimum verified listings<input type="number" name="minimumListings" min={1} defaultValue={area.minimum_listings ?? ''} required /></label>
          <label>Minimum covered districts<input type="number" name="minimumDistricts" min={1} defaultValue={area.minimum_districts ?? ''} required /></label>
          <label>Verification owner<input name="verificationOwner" defaultValue={area.verification_owner ?? ''} required /></label>
          <label>Support owner<input name="supportOwner" defaultValue={area.support_owner ?? ''} required /></label>
          <label>Readiness evidence<input name="readinessReference" defaultValue={area.readiness_reference ?? ''} required /></label>
          <label>Partner acceptance evidence<input name="partnerReference" defaultValue={area.partner_reference ?? ''} required /></label>
          <button>Save readiness and return to planning</button>
        </form>
      </details>
      <form className="card" action={submit.bind(null,'decision',area.code)}>
        <label>Capacity evidence<select name="capacityId"><option value="">Select verified evidence</option>
          {results?.data?.capacity.filter(entry => entry.accepted).map(entry =>
            <option key={entry.id} value={entry.id}>{entry.environment} · {entry.evidence}</option>)}</select></label>
        <label>Recovery evidence<select name="recoveryId"><option value="">Select verified evidence</option>
          {results?.data?.recovery.filter(entry => entry.accepted).map(entry =>
            <option key={entry.id} value={entry.id}>{entry.environment} · {entry.evidence}</option>)}</select></label>
        <label>Decision evidence<input name="evidence" maxLength={240} required /></label>
        <div className="actions">
          {['PLANNING','PAUSED'].includes(area.state) && <button name="action" value="ENROLL">Start enrolment</button>}
          {['ENROLLING','OPEN'].includes(area.state) && <>
            <button name="action" value="OPEN">Approve publication</button>
            <button className="secondary" name="action" value="PAUSE">Pause province</button>
          </>}
        </div>
      </form>
      {!!facilities?.data?.length && <section><h3>Reconciled facilities</h3>
        {facilities.data.map(facility => <details className="card" key={facility.id}>
          <summary>{facility.name} · {facility.locality} · {statusLabel(facility.status)}</summary>
          <p>Facility reference {facility.id}</p>
          <form action={submit.bind(null,'offering',facility.id)}>
            <label>Approved service reference<input name="serviceId" required /></label>
            <label>Booking mode<select name="bookingMode"><option value="CONTACT_ONLY">Contact provider</option>
              <option value="REQUEST">Accept appointment requests</option></select></label>
            <label>Reviewed public address<input name="publicAddress" /></label>
            <label>Reviewed public contact<input name="publicContact" /></label>
            <label>Provider terms if creating the first request policy<textarea name="bookingTerms" maxLength={4000} /></label>
            <label>Verification evidence<input name="evidence" maxLength={240} required /></label>
            <button>Prepare offering for pilot approval</button>
          </form>
        </details>)}
        <nav className="actions" aria-label="Facility pages">
          {identifier.test(after) && <Link href={`?province=${area.code}`}>First page</Link>}
          {facilities.data.length === 50 && <Link href={`?province=${area.code}&after=${facilities.data.at(-1)?.id}`}>Next page</Link>}
        </nav>
      </section>}
    </section>}
    {sources?.data && <section><h2>Institutional source health</h2>
      {!sources.data.length && <p>No approved institutional feeds configured.</p>}
      <ul>{sources.data.map(source => <li key={source.source_id}>
        {source.name} · {source.rollout_code} · {statusLabel(source.status)} · {source.pending_batches} awaiting review
        {source.last_received_at && ` · Received ${timeLabel(source.last_received_at)}`}
      </li>)}</ul>
    </section>}
    {batches?.data && <section><h2>Import review</h2>
      {!batches.data.length && <p>No institutional batches received.</p>}
      <ul>{batches.data.map(item => <li key={item.id}><Link href={`?batch=${item.id}`}>
        {item.external_reference} · {item.rollout_code} · {statusLabel(item.status)} · {timeLabel(item.fetched_at)}
      </Link></li>)}</ul>
      {rows?.data?.map(row => <article className="card" key={row.id}><h3>{row.name}</h3>
        <p>{row.locality} · {row.external_id} · {statusLabel(row.status)}</p>
        {batches.data?.find(item => item.id === batch)?.status === 'REVIEW' && <form action={submit.bind(null,'review',batch)}>
          <input type="hidden" name="row" value={row.id} />
          <label>Matched locality reference<input name="localityId" defaultValue={row.locality_id ?? ''} /></label>
          <label>Existing facility reference<input name="existingFacilityId" defaultValue={row.existing_facility_id ?? ''} /></label>
          <label>Facility type for a new draft<input name="facilityType" /></label>
          <label>Ownership for a new draft<input name="ownership" /></label>
          <label>Review evidence<input name="evidence" maxLength={240} defaultValue={row.evidence ?? ''} required /></label>
          <div className="actions"><button name="action" value="ACCEPT">Accept row</button>
            <button className="secondary" name="action" value="REJECT">Reject row</button></div>
        </form>}
      </article>)}
      {!!rows?.data?.length && batches.data?.find(item => item.id === batch)?.status === 'REVIEW' &&
        <form className="card" action={submit.bind(null,'reconcile',batch)}>
          <label>Reconciliation evidence<input name="evidence" maxLength={240} required /></label>
          <button>Reconcile reviewed batch</button>
        </form>}
    </section>}
  </main>;
}
