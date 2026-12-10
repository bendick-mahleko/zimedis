import { randomUUID } from 'node:crypto';
import Link from 'next/link';
import { notFound } from 'next/navigation';
import { identifier, Params, value } from '../../../discovery';
import { request } from '../../actions';
import { Account, booking, Delegation, Offer, Slot, timeLabel } from '../../api';
import { BookingNav, Notice, SignIn } from '../../components';

export default async function RequestAppointment({ params, searchParams }: {
  params: Promise<{ id: string }>; searchParams: Promise<Params>;
}) {
  const { id } = await params;
  if (!identifier.test(id)) notFound();
  const query = await searchParams;
  const [offer, account] = await Promise.all([booking<Offer>(`/offerings/${id}`), booking<Account>('/account')]);
  const path = `/booking/request/${id}`;
  const retry = value(query, 'retry');
  const key = identifier.test(retry) ? retry : randomUUID();
  const ready = account.data?.id && account.data.consentVersion === account.data.requiredConsentVersion;
  const live = offer.data?.mode === 'LIVE';
  const slots = live && offer.data?.requestable ? (await booking<Slot[]>(`/offerings/${id}/slots`)).data : undefined;
  const grants = ready ? (await booking<Delegation[]>('/delegations')).data?.filter(
    g => g.caregiverId === account.data?.id && !g.revokedAt && Date.parse(g.expiresAt) > Date.now()) : [];
  return <main id="main">
    <BookingNav signedIn={account.status !== 401} />
    <Link href={`/offerings/${id}`}>Return to the offering</Link>
    <h1>Request an appointment</h1>
    <Notice notice={value(query, 'notice')} />
    {account.status === 401 ? <SignIn next={path} /> : !offer.data ? <Notice notice={offer.status === 403 ? 'forbidden'
      : offer.status === 404 ? 'missing' : 'unavailable'} /> : <>
      <h2>{offer.data.serviceName} at {offer.data.facilityName}</h2>
      {!offer.data.requestable ? <p>Contact the provider for appointments.</p> : !ready
        ? <p><Link href={`/booking?resume=${encodeURIComponent(path)}`}>Set up your booking account and consent</Link></p>
        : live && !slots?.length ? <p>No scheduled times currently available.</p>
        : <form action={request} className="card">
          <input type="hidden" name="offeringId" value={id} />
          <input type="hidden" name="requestKey" value={key} />
          <input type="hidden" name="policyVersion" value={offer.data.policyVersion} />
          {grants && grants.length > 0 && <label>Request for <select name="patientId">
            <option value="">Myself</option>{grants.map(g => <option value={g.patientId} key={g.patientId}>Patient {g.patientId}</option>)}
          </select></label>}
          {live ? <label>Scheduled time <select name="slotId" required><option value="">Select a time</option>
            {slots?.map(slot => <option key={slot.id} value={slot.id}>{timeLabel(slot.startsAt)}</option>)}
          </select></label> : <label>Preferred date and time in Zimbabwe <input type="datetime-local" name="start" required /></label>}
          <h3>Provider appointment policy</h3><p className="booking-terms">{offer.data.terms}</p>
          <label className="check"><input type="checkbox" name="acknowledge" value="yes" required /> I accept this provider policy.</label>
          <p>Your appointment will be pending until the provider confirms it.</p>
          <button>Send appointment request</button>
        </form>}
    </>}
  </main>;
}
