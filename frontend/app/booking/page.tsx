import Link from 'next/link';
import { identifier, Params, value } from '../discovery';
import { consent, grant, register, revoke } from './actions';
import { Account, booking, Delegation, Page, timeLabel } from './api';
import { AppointmentList, BookingNav, Notice, SignIn } from './components';
import { bookingPath } from './session';

export default async function Portal({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const after = value(params, 'after');
  const destination = bookingPath(value(params, 'resume'));
  const account = await booking<Account>('/account');
  const patient = account.data;
  const [list, delegations] = patient?.id ? await Promise.all([
    booking<Page>(`/appointments${identifier.test(after) ? `?after=${after}` : ''}`),
    booking<Delegation[]>('/delegations'),
  ]) : [];
  return <main id="main">
    <BookingNav signedIn={account.status !== 401} />
    <h1>Patient booking portal</h1>
    <nav className="actions" aria-label="Patient support"><Link href="/booking/feedback">Give pilot feedback</Link>
      <Link href="/booking/privacy">Privacy requests</Link></nav>
    <Notice notice={value(params, 'notice')} />
    {account.status === 401 && <><p>Verify your email when registering to use appointment requests.</p>
      <SignIn next="/booking" /></>}
    {account.status === 403 && <Notice notice="forbidden" />}
    {account.status >= 500 && <Notice notice="unavailable" />}
    {patient && !patient.id && <form action={register}>
      <input type="hidden" name="resume" value={destination} /><button>Create booking account</button></form>}
    {patient?.id && <>
      <p>Your booking account code is <code>{patient.id}</code>. Share it with the patient who wants to grant you caregiver access.</p>
      <section className="card">
        <h2>Booking consent</h2>
        <p>To request an appointment, agree to share your booking reference and appointment time with the selected
          provider and its authorised staff. Booking history records request activity. Share a caregiver grant only
          with someone you want to request appointments on your behalf. You can withdraw consent or revoke a grant here.</p>
        <form action={consent}>
          <input type="hidden" name="resume" value={destination} />
          <input type="hidden" name="version" value={patient.requiredConsentVersion} />
          {patient.consentVersion === patient.requiredConsentVersion
            ? <button name="accepted" value="false" className="secondary">Withdraw booking consent</button>
            : <button name="accepted" value="true">Agree to booking consent</button>}
        </form>
      </section>
      <p><Link href={destination === '/booking' ? '/' : destination}>
        {destination === '/booking' ? 'Find a provider to request an appointment' : 'Return to the appointment request'}</Link></p>
      <h2>Appointments</h2>
      {list?.data ? <AppointmentList page={list.data} after={after} /> : <Notice notice="unavailable" />}
      <h2>Caregiver access</h2>
      <p>A caregiver can request appointments for you and see or cancel requests they submitted while the grant is active.</p>
      {delegations?.data?.map(entry => <div className="card" key={`${entry.patientId}/${entry.caregiverId}`}>
        <p>{entry.patientId === patient.id ? 'Granted to caregiver' : 'Granted by patient'}{' '}
          <code>{entry.patientId === patient.id ? entry.caregiverId : entry.patientId}</code></p>
        <p>{entry.revokedAt ? `Revoked ${timeLabel(entry.revokedAt)}` : `Ends ${timeLabel(entry.expiresAt)}`}</p>
        {entry.patientId === patient.id && !entry.revokedAt && <form action={revoke}>
          <input type="hidden" name="caregiverId" value={entry.caregiverId} /><button className="secondary">Revoke access</button>
        </form>}
      </div>)}
      {patient.consentVersion === patient.requiredConsentVersion && <form action={grant} className="card">
        <div className="grid">
          <label>Caregiver account code <input name="caregiverId" required maxLength={36} /></label>
          <label>Expiry in Zimbabwe time <input name="expiresAt" type="datetime-local" required /></label>
        </div>
        <p>Grants can last up to 90 days.</p>
        <button>Grant caregiver access</button>
      </form>}
    </>}
  </main>;
}
