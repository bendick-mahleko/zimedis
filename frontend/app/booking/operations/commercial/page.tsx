import Link from 'next/link';
import { discovery, type Params, value } from '../../../discovery';
import { api, timeLabel } from '../../api';
import { BookingNav, SignIn, statusLabel } from '../../components';
import { commercialCommand } from '../../commercial/actions';
import { CommercialNotice, type Flags } from '../../commercial/shared';

type Release = { capability: string; enabled: boolean; agreement_evidence: string | null; privacy_evidence: string | null;
  acceptance_evidence: string | null; operations_evidence: string | null };
type Invoice = { id: string; tenant_id: string; plan_code: string; amount: number; currency: string; status: string };
type Payment = { id: string; amount: number; currency: string; status: string; provider_reference: string | null;
  settlement_reference: string | null; refund_reference: string | null };
type Event = { id: string; offering_id: string; starts_at: string; capacity: number; status: string; reviewed_at: string | null };
type Review = { id: string; offering_id: string; topic: string; experience: string; status: string; dispute_reference: string | null };
type Connection = { id: string; offering_id: string; revision: number; refreshed_at: string | null; revoked_at: string | null };
type Source = { id: string; topic: string; title: string; expiresAt: string; revokedAt: string | null };
const path = '/api/v1/commercial/operations';
const action = commercialCommand.bind(null, 'operations');

export default async function CommercialOperations({ searchParams }: { searchParams: Promise<Params> }) {
  const [releases, effective] = await Promise.all([
    api<Release[]>(`${path}/releases`), discovery<Flags>('/api/v1/commercial/status'),
  ]);
  const signedIn = releases.status !== 401;
  const [invoices, payments, events, reviews, connections, sources] = releases.data ? await Promise.all([
    api<Invoice[]>(`${path}/invoices`), api<Payment[]>(`${path}/payments`),
    api<Event[]>(`${path}/outreach`), api<Review[]>(`${path}/reviews`),
    api<Connection[]>(`${path}/external`), api<Source[]>(`${path}/navigation`),
  ]) : [];
  return <main id="main">
    <BookingNav signedIn={signedIn} />
    <Link href="/booking/operations">Operations</Link>
    <h1>Commercial operations</h1>
    <CommercialNotice value={value(await searchParams, 'notice')} />
    {!releases.data && <p><SignIn next="/booking/operations/commercial" provider /></p>}
    {releases.data && <section>
      <h2>Workstream release controls</h2>
      <p>Opening a workstream requires release authority, a current pilot scale decision and approved evidence.</p>
      <div className="cards">{releases.data.map(row => <form className="card" key={row.capability} action={action.bind(null, 'release')}>
        <h3>{statusLabel(row.capability)}</h3>
        <p>Configured {row.enabled ? 'open' : 'closed'} · Effective {effective.data?.[row.capability as keyof Flags] ? 'open' : 'closed'}</p>
        <input type="hidden" name="id" value={row.capability} />
        <Evidence label="Agreement or policy evidence" name="agreement" value={row.agreement_evidence} optional />
        <Evidence label="Privacy approval evidence" name="privacy" value={row.privacy_evidence} optional />
        <Evidence label="Acceptance test evidence" name="acceptance" value={row.acceptance_evidence} optional />
        <Evidence label="Operational approval evidence" name="operations" value={row.operations_evidence} optional />
        <Evidence label="Release decision reference" />
        <div className="actions"><button name="action" value="OPEN">Approve opening</button>
          <button name="action" value="CLOSE" className="secondary">Close</button></div>
      </form>)}</div>
    </section>}
    {invoices?.data && <section>
      <h2>Manual billing</h2>
      <form className="card" action={action.bind(null, 'plan')}>
        <label>Plan code from operations<input name="id" pattern="[A-Z][A-Z0-9_]{0,39}" required /></label>
        <Money />
        <Evidence label="Approved billing terms reference" />
        <button>Set monthly plan terms</button>
      </form>
      {invoices.data.map(invoice => <article className="card" key={invoice.id}>
        <p>{invoice.plan_code} · {invoice.currency} {invoice.amount} · {statusLabel(invoice.status)}</p>
        <p>Invoice {invoice.id} · Provider {invoice.tenant_id}</p>
        {invoice.status === 'OPEN' && <form action={action.bind(null, 'settle')}>
          <input type="hidden" name="id" value={invoice.id} />
          <Money currency={invoice.currency} />
          <Evidence label="Verified settlement reference" />
          <button>Record settlement</button>
        </form>}
      </article>)}
    </section>}
    {payments?.data && <section>
      <h2>Payment reconciliation</h2>
      {!payments.data.length && <p>No payment records.</p>}
      {payments.data.map(payment => <article className="card" key={payment.id}>
        <p>{payment.id} · {payment.currency} {payment.amount} · {statusLabel(payment.status)}</p>
        {payment.provider_reference && <p>Provider transaction {payment.provider_reference}</p>}
        {payment.settlement_reference && <p>Settlement {payment.settlement_reference}</p>}
        {payment.refund_reference && <p>Refund {payment.refund_reference}</p>}
        {['REFUND_REQUESTED','REFUND_PENDING'].includes(payment.status) && <form action={action.bind(null, 'refund')}>
          <input type="hidden" name="id" value={payment.id} /><Evidence label="Refund review evidence" />
          <button>{payment.status === 'REFUND_PENDING' ? 'Retry refund dispatch' : 'Approve full refund'}</button>
        </form>}
      </article>)}
    </section>}
    {events?.data && <section><h2>Visiting specialist events</h2>
      {!events.data.length && <p>No events awaiting review.</p>}
      {events.data.map(event => <article className="card" key={event.id}>
        <p>{event.offering_id} · {timeLabel(event.starts_at)} · {event.capacity} places · {statusLabel(event.status)}</p>
        {event.reviewed_at && <p>Last reviewed {timeLabel(event.reviewed_at)}</p>}
        {event.status !== 'CANCELLED' && <form action={action.bind(null, 'outreach')}>
          <input type="hidden" name="id" value={event.id} /><Evidence label="Event decision reference" />
          <div className="actions">{Date.parse(event.starts_at)>Date.now() &&
            <button name="action" value="APPROVE">{event.status === 'PROPOSED' ? 'Approve' : 'Confirm current details'}</button>}
            <button name="action" value="CANCEL" className="secondary">Cancel event</button></div>
        </form>}
      </article>)}
    </section>}
    {reviews?.data && <section><h2>Review moderation and disputes</h2>
      {!reviews.data.length && <p>No reviews awaiting moderation.</p>}
      {reviews.data.map(review => <article className="card" key={review.id}>
        <p>{review.offering_id} · {statusLabel(review.topic)} · {statusLabel(review.experience)} · {statusLabel(review.status)}</p>
        {review.dispute_reference && <p>Dispute evidence {review.dispute_reference}</p>}
        {['PENDING','DISPUTED'].includes(review.status) && <form action={action.bind(null, 'review')}>
          <input type="hidden" name="id" value={review.id} /><Evidence label="Moderation evidence reference" />
          <div className="actions"><button name="action" value="PUBLISHED">Publish</button>
            <button name="action" value="REJECTED" className="secondary">Reject</button></div>
        </form>}
      </article>)}
    </section>}
    {connections?.data && <section><h2>External scheduling</h2>
      <form className="card" action={action.bind(null, 'external')}>
        <label>Offering reference<input name="offering" required /></label>
        <label>Partner booking URL<input type="url" name="url" required /></label>
        <Evidence label="Executed contract reference" />
        <button>Register schedule connection</button>
      </form>
      {connections.data.map(connection => <article className="card" key={connection.id}>
        <p>Connection {connection.id} · Offering {connection.offering_id}</p>
        <p>{connection.revoked_at ? 'Revoked' : connection.refreshed_at ? `Revision ${connection.revision} · ${timeLabel(connection.refreshed_at)}` : 'Waiting for first snapshot'}</p>
        {!connection.revoked_at && <form action={action.bind(null, 'externalRevoke')}>
          <input type="hidden" name="id" value={connection.id} /><button>Revoke connection</button>
        </form>}
      </article>)}
    </section>}
    {sources?.data && <section><h2>Directory help sources</h2>
      <form className="card" action={action.bind(null, 'source')}>
        <label>Approved source reference<input name="source" required /></label>
        <label>Topic<select name="topic">{['SEARCH','BOOKING','PRICE','MEDICAL_AID','ACCESSIBILITY'].map(topic =>
          <option key={topic} value={topic}>{statusLabel(topic)}</option>)}</select></label>
        <label>Citation title<input name="title" maxLength={120} required /></label>
        <label>Reviewed public guidance<textarea name="text" maxLength={500} required /></label>
        <label>Destination<select name="url"><option value="/">Directory</option><option value="/booking">Booking</option><option value="/status">Service status</option></select></label>
        <label>Expiry (Zimbabwe time)<input type="datetime-local" name="time" required /></label>
        <button>Approve published guidance</button>
      </form>
      {sources.data.map(source => <article className="card" key={source.id}>
        <p>{source.title} · {statusLabel(source.topic)} · {source.revokedAt ? 'Revoked' : `Expires ${timeLabel(source.expiresAt)}`}</p>
        {!source.revokedAt && <form action={action.bind(null, 'sourceRevoke')}>
          <input type="hidden" name="id" value={source.id} /><button>Revoke guidance</button>
        </form>}
      </article>)}
    </section>}
  </main>;
}

function Evidence({ label, name = 'evidence', value, optional = false }: { label: string; name?: string; value?: string | null; optional?: boolean }) {
  return <label>{label}<input name={name} defaultValue={value ?? ''} required={!optional} maxLength={240} /></label>;
}

function Money({ currency }: { currency?: string }) {
  return <>
    <label>Verified amount<input name="amount" type="number" step="0.0001" min="0.0001" required /></label>
    <label>Currency<select name="currency" defaultValue={currency ?? 'USD'}><option>USD</option><option>ZWG</option></select></label>
  </>;
}
