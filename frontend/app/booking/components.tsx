import Link from 'next/link';
import { signOut } from './actions';
import { type Page, timeLabel } from './api';

const notices: Record<string, string> = {
  configuration: 'Booking sign-in is unavailable in this environment.',
  login: 'Sign in again to continue.',
  input: 'Check the form values and try again.',
  forbidden: 'Check that your email is verified and that you have permission to perform this action.',
  missing: 'The booking resource is unavailable.',
  conflict: 'The appointment, slot, or provider policy changed. Review the current details before retrying.',
  unavailable: 'Booking is temporarily unavailable. Try again shortly.',
  registered: 'Your booking account is ready.',
  consent: 'Your booking consent was updated.',
  delegation: 'Caregiver access granted.',
  revoked: 'Caregiver access revoked.',
  updated: 'Appointment updated.',
  slot: 'Slot added.',
};

export function Notice({ notice }: { notice: string }) {
  return Object.hasOwn(notices, notice) ? <p className="card" role="status">{notices[notice]}</p> : null;
}

export function BookingNav({ signedIn }: { signedIn: boolean }) {
  return <nav className="actions" aria-label="Booking">
    <Link href="/">Directory</Link><Link href="/booking">Patient portal</Link><Link href="/booking/provider">Provider queue</Link>
    <Link href="/booking/notifications">Notifications</Link>
    <Link href="/booking/commercial">Additional services</Link>
    {signedIn && <form action={signOut}><button className="secondary">Sign out</button></form>}
  </nav>;
}

export function SignIn({ next, provider }: { next: string; provider?: boolean }) {
  return <a href={`/oidc/login?next=${encodeURIComponent(next)}`}>{provider ? 'Sign in with MFA' : 'Sign in or register'}</a>;
}

export function statusLabel(status: string) {
  return status === 'PENDING' ? 'Pending provider confirmation' : status.replaceAll('_', ' ').toLowerCase();
}

export function AppointmentList({ page, provider, after }: { page: Page; provider?: boolean; after: string }) {
  const path = provider ? '/booking/provider' : '/booking';
  return <>
    {page.appointments.length === 0 && <p>No appointments on this page.</p>}
    <div className="cards">{page.appointments.map(item => <article className="card" key={item.id}>
      <h3><Link href={`/booking/appointments/${item.id}${provider ? '?provider=true' : ''}`}>
        {item.serviceName} at {item.facilityName}</Link></h3>
      <p>{timeLabel(item.preferredStart)} · {statusLabel(item.status)}</p>
      {item.alternativeStart && <p>{item.status === 'CONFIRMED' ? 'Reschedule requested' : 'Alternative offered'}</p>}
      <p className="muted">Reference {item.id}</p>
    </article>)}</div>
    <nav className="actions" aria-label="Appointment pages">
      {after && <Link href={path}>First page</Link>}
      {page.next && <Link href={`${path}?after=${page.next}`}>Next page</Link>}
    </nav>
  </>;
}
