import Link from 'next/link';
import { notFound } from 'next/navigation';
import { identifier, Params, value } from '../../../discovery';
import { changeAppointment } from '../../actions';
import { booking, Detail, Slot, timeLabel } from '../../api';
import { BookingNav, Notice, SignIn, statusLabel } from '../../components';

export default async function AppointmentDetail({ params, searchParams }: {
  params: Promise<{ id: string }>; searchParams: Promise<Params>;
}) {
  const { id } = await params;
  if (!identifier.test(id)) notFound();
  const query = await searchParams;
  const provider = value(query, 'provider') === 'true';
  const result = await booking<Detail>(`/appointments/${id}?provider=${provider}`);
  const a = result.data?.appointment;
  const started = a && Date.parse(a.preferredStart) <= Date.now();
  const pending = a?.status === 'PENDING' && Date.parse(a.expiresAt) > Date.now() && !started;
  const confirmed = a?.status === 'CONFIRMED';
  const canReschedule = confirmed && !started && !a.alternativeStart;
  const slots = a?.slotId && canReschedule && !provider
    ? (await booking<Slot[]>(`/offerings/${a.offeringId}/slots`)).data?.filter(slot => slot.id !== a.slotId) : undefined;

  function command(action: string, label: string, time?: 'manual' | 'slot') {
    if (!a) return null;
    return <form className="card" action={changeAppointment}>
      <input type="hidden" name="id" value={a.id} />
      <input type="hidden" name="version" value={a.version} />
      <input type="hidden" name="provider" value={String(provider)} />
      <input type="hidden" name="action" value={action} />
      {time === 'manual' && <label>New date and time in Zimbabwe <input type="datetime-local" name="start" required /></label>}
      {time === 'slot' && <label>Replacement slot <select name="slotId" required><option value="">Select a time</option>
        {slots?.map(slot => <option key={slot.id} value={slot.id}>{timeLabel(slot.startsAt)}</option>)}
      </select></label>}
      <button className={action === 'CANCEL' ? 'secondary' : undefined}>{label}</button>
    </form>;
  }

  return <main id="main">
    <BookingNav signedIn={result.status !== 401} />
    <h1>Appointment details</h1>
    <Notice notice={value(query, 'notice')} />
    {result.status === 401 || (provider && result.status === 403)
      ? <SignIn next={provider ? '/booking/provider' : `/booking/appointments/${id}`} provider={provider} />
      : a && result.data ? <>
        <h2>{a.serviceName} at {a.facilityName}</h2>
        <section className="card">
          <dl>
            <dt>Reference</dt><dd>{a.id}</dd>
            <dt>Status</dt><dd>{statusLabel(a.status)}</dd>
            <dt>{confirmed ? 'Confirmed time' : 'Requested time'}</dt><dd>{timeLabel(a.preferredStart)}</dd>
            {a.status === 'PENDING' && <><dt>Request deadline</dt><dd>{timeLabel(a.expiresAt)}</dd></>}
            {a.alternativeStart && <><dt>{confirmed ? 'Requested replacement time' : 'Provider alternative'}</dt>
              <dd>{timeLabel(a.alternativeStart)}</dd></>}
            {a.replacementUntil && <><dt>Replacement hold expires</dt><dd>{timeLabel(a.replacementUntil)}</dd></>}
          </dl>
          <details><summary>Agreed provider policy (version {a.policyVersion})</summary>
            <p className="booking-terms">{result.data.terms}</p></details>
        </section>
        <h2>Actions</h2>
        <div className="cards">
          {provider && pending && !a.alternativeStart && command('CONFIRM', 'Confirm appointment')}
          {provider && pending && !a.slotId && command('OFFER_ALTERNATIVE', 'Offer an alternative', 'manual')}
          {provider && pending && command('DECLINE', 'Decline request')}
          {!provider && pending && a.alternativeStart && command('ACCEPT_ALTERNATIVE', 'Accept the proposed time')}
          {(pending || (confirmed && !started)) && command('CANCEL', 'Cancel appointment')}
          {provider && confirmed && started && command('COMPLETE', 'Mark completed')}
          {provider && confirmed && started && command('NO_SHOW', 'Mark no-show')}
          {!provider && canReschedule && (!a.slotId || Boolean(slots?.length)) &&
            command('REQUEST_RESCHEDULE', 'Request reschedule', a.slotId ? 'slot' : 'manual')}
          {provider && confirmed && !started && a.alternativeStart && <>
            {command('CONFIRM_RESCHEDULE', 'Confirm replacement time')}
            {command('DECLINE_RESCHEDULE', 'Decline reschedule')}
          </>}
        </div>
        {provider && a.slotId && <Link href={`/booking/provider/schedule/${a.offeringId}`}>Manage offering slots</Link>}
        <h2>Appointment history</h2>
        <ol>{result.data.history.map((entry, index) => <li key={index}>
          {entry.action.replaceAll('_', ' ').toLowerCase()} · {timeLabel(entry.occurredAt)}
        </li>)}</ol>
      </> : <Notice notice={result.status === 404 ? 'missing' : result.status === 403 ? 'forbidden' : 'unavailable'} />}
  </main>;
}
