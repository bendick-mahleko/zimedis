import Link from 'next/link';
import { discovery, identifier, type Params, value } from '../../../discovery';
import { api, timeLabel } from '../../api';
import { BookingNav, SignIn, statusLabel } from '../../components';
import { commercialCommand } from '../../commercial/actions';
import { CommercialNotice, type Flags } from '../../commercial/shared';

type Tenant = { tenant_id: string; label: string };
type Plan = { code: string; name: string; version: number; amount: number; currency: string };
type Billing = { entitlement: string; invoices: { id: string; plan_code: string; amount: number; currency: string; status: string }[] };
type Referral = { id: string; direction: string; destination: string; status: string; consent_expires_at: string };
type Review = { review_id: string; topic: string; experience: string; status: string };
const path = '/api/v1/commercial';

export default async function ProviderCommercial({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const [tenants, status] = await Promise.all([api<Tenant[]>(`${path}/subscriptions/tenants`), discovery<Flags>(`${path}/status`)]);
  const signedIn = tenants.status !== 401;
  const requested = value(params, 'tenant');
  const tenant = tenants.data?.find(row => row.tenant_id === requested)?.tenant_id ?? tenants.data?.[0]?.tenant_id ?? '';
  const flags = status.data;
  const [plans, billing, referrals, reviews] = await Promise.all([
    tenant && flags?.SUBSCRIPTIONS ? api<Plan[]>(`${path}/subscriptions/plans`) : null,
    tenant ? api<Billing>(`${path}/subscriptions/${tenant}`) : null,
    tenant && flags?.OUTREACH ? api<Referral[]>(`${path}/referrals/tenants/${tenant}`) : null,
    tenant && flags?.REVIEWS ? api<Review[]>(`${path}/reviews/tenants/${tenant}`) : null,
  ]);
  const action = commercialCommand.bind(null, 'provider');
  return <main id="main">
    <BookingNav signedIn={signedIn} />
    <h1>Provider services</h1>
    <CommercialNotice value={value(params, 'notice')} />
    {!signedIn && <p><SignIn next="/booking/provider/commercial" provider /></p>}
    {signedIn && !tenant && <p>No provider organisation is available. <SignIn next="/booking/provider/commercial" provider /></p>}
    {!!tenants.data?.length && <nav className="actions" aria-label="Provider organisations">
      {tenants.data.filter(row => identifier.test(row.tenant_id)).map(row => <Link key={row.tenant_id}
        aria-current={row.tenant_id === tenant ? 'page' : undefined} href={`?tenant=${row.tenant_id}`}>{row.label}</Link>)}
    </nav>}
    {billing?.data && <section className="card">
      <h2>Subscription and invoices</h2>
      <p>Current plan {billing.data.entitlement}</p>
      {billing.data.invoices.length > 0 && <ul>{billing.data.invoices.map(invoice => <li key={invoice.id}>
        {invoice.plan_code} · {invoice.currency} {invoice.amount} · {statusLabel(invoice.status)} · {invoice.id}
      </li>)}</ul>}
      {!!plans?.data?.length && <form action={action.bind(null, 'invoice')}>
        <input type="hidden" name="tenant" value={tenant} /><input type="hidden" name="id" value={tenant} />
        <label>Monthly plan<select name="plan">{plans.data.map(plan => <option key={plan.code} value={`${plan.code}:${plan.version}`}>
          {plan.name} · {plan.currency} {plan.amount}</option>)}</select></label>
        <button>Request manual invoice</button>
      </form>}
      {(billing.data.entitlement !== 'FREE' || billing.data.invoices.some(invoice => invoice.status === 'OPEN')) &&
        <form action={action.bind(null, 'cancel')}>
          <input type="hidden" name="tenant" value={tenant} /><input type="hidden" name="id" value={tenant} />
          <button className="secondary">Return to free listing and void open invoice</button>
        </form>}
    </section>}
    {tenant && flags?.OUTREACH && <section className="card">
      <h2>Propose a visiting specialist event</h2>
      <form action={action.bind(null, 'outreach')}>
        <input type="hidden" name="tenant" value={tenant} />
        <label>Offering reference<input name="offering" required /></label>
        <label>Start time (Zimbabwe)<input type="datetime-local" name="time" required /></label>
        <label>Capacity<input type="number" name="capacity" min={1} max={500} required /></label>
        <button>Send for approval</button>
      </form>
    </section>}
    {!!referrals?.data?.length && <section><h2>Authorised referrals</h2>
      {referrals.data.map(referral => <form className="card" key={referral.id} action={action.bind(null, 'refer')}>
        <p>{referral.destination} · {statusLabel(referral.status)} · Consent expires {timeLabel(referral.consent_expires_at)}</p>
        <p>Referral reference {referral.id}</p>
        <input type="hidden" name="id" value={referral.id} /><input type="hidden" name="tenant" value={tenant} />
        {referral.direction === 'SOURCE' && referral.status === 'CONSENTED' && <button name="action" value="SEND">Send referral</button>}
        {referral.direction === 'TARGET' && referral.status === 'REQUESTED' && <div className="actions">
          <button name="action" value="ACCEPT">Accept</button><button name="action" value="DECLINE">Decline</button>
        </div>}
      </form>)}
    </section>}
    {!!reviews?.data?.length && <section><h2>Moderated experience reviews</h2>
      {reviews.data.map(review => <form className="card" key={review.review_id} action={action.bind(null, 'dispute')}>
        <p>{statusLabel(review.topic)} · {statusLabel(review.experience)} · {statusLabel(review.status)}</p>
        <input type="hidden" name="id" value={review.review_id} /><input type="hidden" name="tenant" value={tenant} />
        {review.status === 'PUBLISHED' && <><label>Dispute evidence reference<input name="evidence" maxLength={240} required /></label>
          <button>Submit dispute</button></>}
      </form>)}
    </section>}
  </main>;
}
