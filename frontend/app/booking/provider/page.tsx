import Link from 'next/link';
import { identifier, Params, value } from '../../discovery';
import { booking, Page } from '../api';
import { AppointmentList, BookingNav, Notice, SignIn } from '../components';

export default async function ProviderQueue({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const after = value(params, 'after');
  const page = await booking<Page>(`/provider/appointments${identifier.test(after) ? `?after=${after}` : ''}`);
  const offering = value(params, 'offering');
  return <main id="main">
    <BookingNav signedIn={page.status !== 401} />
    <h1>Provider appointment queue</h1>
    <nav className="actions" aria-label="Provider services"><Link href="/booking/provider/pilot">Pilot participation</Link>
      <Link href="/booking/provider/commercial">Provider services and billing</Link></nav>
    <Notice notice={value(params, 'notice')} />
    {page.status === 401 || page.status === 403 ? <><p>Use your provider or receptionist account.</p>
      <SignIn next="/booking/provider" provider /></>
      : page.data ? <>
        <h2>Appointment requests and decisions</h2>
        <AppointmentList page={page.data} after={after} provider />
        {identifier.test(offering) && <Link href={`/booking/provider/schedule/${offering}`}>Manage slots</Link>}
      </> : <Notice notice="unavailable" />}
  </main>;
}
