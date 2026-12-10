import Link from 'next/link';
import { redirect } from 'next/navigation';
import { assurancePath } from '../../assurance';
import { identifier, type Params, value } from '../../discovery';
import { api, timeLabel } from '../api';
import { BookingNav, SignIn, statusLabel } from '../components';

type Request = { id: string; kind: string; state: string; submitted_at: string; due_on: string;
  decision_message: string | null; access_until: string | null };
const route = '/booking/privacy';
const categories = { ACCESS: 'Access my data', CORRECTION: 'Correct my data', DELETION: 'Request deletion',
  RESTRICTION: 'Restrict optional processing', LIFT_RESTRICTION: 'Lift a processing restriction' };

async function submit(form: FormData) {
  'use server';
  const id = String(form.get('id') ?? '');
  const kind = String(form.get('kind') ?? '');
  let result = { status: 400 };
  if (identifier.test(id)) result = await api(`${assurancePath}/privacy/requests/${id}/cancel`, {});
  else if (Object.hasOwn(categories,kind)) {
    result = await api(`${assurancePath}/privacy/requests`, { kind, details: String(form.get('details') ?? '').trim() });
  }
  redirect(`${route}?notice=${result.status < 300 ? 'saved' : 'error'}`);
}

export default async function PrivacyPage({ searchParams }: { searchParams: Promise<Params> }) {
  const requests = await api<Request[]>(`${assurancePath}/privacy/requests`);
  const notice = value(await searchParams,'notice');
  return <main id="main">
    <BookingNav signedIn={requests.status !== 401} />
    <h1>Privacy requests</h1>
    <p>Request access to or correction of your data, ask for a restriction, or request deletion. You can follow the decision here.</p>
    {notice === 'saved' && <p className="card" role="status">Request updated.</p>}
    {notice === 'error' && <p className="card" role="status">The request could not be updated. Check the current state and try again.</p>}
    {requests.status === 401 ? <p><SignIn next={route} /></p> : !requests.data && <p>Privacy requests are currently unavailable.</p>}
    {requests.data && <>
      <form className="card" action={submit}>
        <label>What would you like to request?
          <select name="kind">{Object.entries(categories).map(([key,title]) => <option key={key} value={key}>{title}</option>)}</select>
        </label>
        <label>Reference or details for the reviewer<textarea name="details" maxLength={500} /></label>
        <p>Keep medical details and passwords out of this form.</p>
        <button>Submit request</button>
      </form>
      <h2>My requests</h2>
      {!requests.data.length && <p>You have no privacy requests.</p>}
      {requests.data.map(request => <article className="card" key={request.id}>
        <h3>{categories[request.kind as keyof typeof categories] ?? statusLabel(request.kind)}</h3>
        <p>{statusLabel(request.state)} · Submitted {timeLabel(request.submitted_at)}</p>
        {['SUBMITTED','IN_REVIEW'].includes(request.state) && <>
          <p>Expected response by {request.due_on}</p>
          <form action={submit}><input type="hidden" name="id" value={request.id} />
            <button type="submit" className="secondary">Cancel request</button></form>
        </>}
        {request.decision_message && <p>{request.decision_message}</p>}
        {request.access_until && Date.parse(request.access_until)>Date.now() && <div>
          <p>Your export is available until {timeLabel(request.access_until)}.</p>
          <ul>{[['account','Account'],['appointments','Appointments'],['payments','Payments']].map(([key,title]) => <li key={key}>
            <a href={`${route}/export/${request.id}?dataset=${key}`} download>Download {title.toLowerCase()} data</a>
          </li>)}</ul>
        </div>}
      </article>)}
    </>}
    <p><Link href="/support">Support information</Link></p>
  </main>;
}
