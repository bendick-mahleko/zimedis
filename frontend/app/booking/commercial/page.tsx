import Link from 'next/link';
import { discovery, type Params, value } from '../../discovery';
import { api, timeLabel } from '../api';
import { BookingNav, SignIn, statusLabel } from '../components';
import { commercialCommand } from './actions';
import { NavigationHelp } from './navigation';
import { CommercialNotice, type Flags } from './shared';

type Outreach = { id: string; service_name: string; facility_name: string; locality_name: string; starts_at: string; places_remaining: number };
type Quote = { appointment_id: string; price_id: string; service_name: string; facility_name: string; amount: number; currency: string; fee_type: string };
type Receipt = { id: string; amount: number; currency: string; status: string };
type Referral = { id: string; status: string; destination: string; consent_expires_at: string };
type Candidate = { id: string; service_name: string; facility_name: string };
type Notice = { id: string; kind: string; reference: string; created_at: string };
const path = '/api/v1/commercial';

export default async function CommercialPage({ searchParams }: { searchParams: Promise<Params> }) {
  const [status, events, notices] = await Promise.all([
    discovery<Flags>(`${path}/status`), discovery<Outreach[]>(`${path}/outreach`), api<Notice[]>(`${path}/notices`),
  ]);
  const signedIn = notices.status !== 401;
  const flags = status.data;
  const [quotes, receipts, referrals, candidates] = await Promise.all([
    signedIn && flags?.PAYMENTS ? api<Quote[]>(`${path}/payments/quotes`) : null,
    signedIn ? api<Receipt[]>(`${path}/payments`) : null,
    signedIn ? api<Referral[]>(`${path}/referrals`) : null,
    signedIn && flags?.REVIEWS ? api<Candidate[]>(`${path}/reviews/eligible`) : null,
  ]);
  const action = commercialCommand.bind(null, 'patient');
  return <main id="main">
    <BookingNav signedIn={signedIn} />
    <h1>Additional booking services</h1>
    <CommercialNotice value={value(await searchParams, 'notice')} />
    {!signedIn && <p><SignIn next="/booking/commercial" /></p>}
    {!Object.values(flags ?? {}).some(Boolean) && <p>Additional services are currently closed. <Link href="/booking">Visit the patient portal</Link>.</p>}
    {signedIn && flags?.NAVIGATION && <NavigationHelp />}
    {flags?.OUTREACH && <section>
      <h2>Visiting specialist events</h2>
      {!events.data?.length && <p>No upcoming events.</p>}
      <div className="cards">{events.data?.map(event => <article className="card" key={event.id}>
        <h3>{event.service_name} at {event.facility_name}</h3>
        <p>{event.locality_name} · {timeLabel(event.starts_at)} · {event.places_remaining} places</p>
        {signedIn && event.places_remaining > 0 && <form action={action.bind(null, 'interest')}>
          <input type="hidden" name="id" value={event.id} /><button>Register interest</button>
        </form>}
      </article>)}</div>
    </section>}
    {signedIn && flags?.OUTREACH && <section className="card">
      <h2>Authorise a referral</h2>
      <form action={action.bind(null, 'consent')}>
        <label>Appointment reference<input name="appointment" required /></label>
        <label>Destination offering reference<input name="offering" required /></label>
        <label><input type="checkbox" name="accepted" required />
          I authorise the two providers to coordinate this referral for 30 days using references and status.</label>
        <button>Record consent</button>
      </form>
    </section>}
    {!!referrals?.data?.length && <section>
      <h2>My referrals</h2>
      {referrals.data.map(referral => <form className="card" key={referral.id} action={action.bind(null, 'withdraw')}>
        <p>{referral.destination} · {statusLabel(referral.status)} · Consent expires {timeLabel(referral.consent_expires_at)}</p>
        {!['EXPIRED','WITHDRAWN'].includes(referral.status) && <><input type="hidden" name="id" value={referral.id} /><button>Withdraw consent</button></>}
      </form>)}
    </section>}
    {signedIn && (flags?.PAYMENTS || !!receipts?.data?.length) && <section>
      <h2>Payments</h2>
      {flags?.PAYMENTS && !quotes?.data?.length && <p>There are no confirmed appointments with a current fixed price available for payment.</p>}
      {quotes?.data?.map(quote => <form className="card" key={`${quote.appointment_id}-${quote.price_id}`} action={action.bind(null, 'checkout')}>
        <p>{quote.service_name} at {quote.facility_name} · {quote.currency} {quote.amount} · {statusLabel(quote.fee_type)}</p>
        <input type="hidden" name="appointment" value={quote.appointment_id} />
        <input type="hidden" name="price" value={quote.price_id} />
        <button>Continue to payment provider</button>
      </form>)}
      {!!receipts?.data?.length && <h3>Receipts</h3>}
      {receipts?.data?.map(receipt => <form className="card" key={receipt.id} action={action.bind(null, 'requestRefund')}>
        <p>{receipt.currency} {receipt.amount} · {statusLabel(receipt.status)}</p><p>Payment reference {receipt.id}</p>
        {receipt.status === 'PAID' && <><input type="hidden" name="id" value={receipt.id} /><button>Request refund</button></>}
      </form>)}
    </section>}
    {signedIn && flags?.REVIEWS && <section>
      <h2>Review a completed appointment</h2>
      {!candidates?.data?.length && <p>No completed appointments available for review.</p>}
      {candidates?.data?.map(candidate => <form className="card" key={candidate.id} action={action.bind(null, 'review')}>
        <p>{candidate.service_name} at {candidate.facility_name}</p>
        <input type="hidden" name="appointment" value={candidate.id} />
        <label>Topic<select name="topic"><option>COMMUNICATION</option><option>SCHEDULING</option><option>ACCESSIBILITY</option></select></label>
        <label>Experience<select name="experience"><option>EASY</option><option>MIXED</option><option>DIFFICULT</option></select></label>
        <button>Send for moderation</button>
      </form>)}
    </section>}
    {!!notices.data?.length && <section><h2>Service updates</h2><ul>
      {notices.data.map(notice => <li key={notice.id}>{statusLabel(notice.kind)} · {timeLabel(notice.created_at)} · {notice.reference}</li>)}
    </ul></section>}
  </main>;
}
