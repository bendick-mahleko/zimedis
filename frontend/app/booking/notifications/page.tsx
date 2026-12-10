import { redirect } from 'next/navigation';
import { Params, value } from '../../discovery';
import { api } from '../api';
import { BookingNav, Notice, SignIn } from '../components';

type Preference = { channel: 'EMAIL' | 'SMS'; enabled: boolean; available: boolean };

async function update(data: FormData) {
  'use server';
  const channel = data.get('channel');
  const enabled = data.get('enabled');
  if ((channel !== 'EMAIL' && channel !== 'SMS') || (enabled !== 'true' && enabled !== 'false')) {
    redirect('/booking/notifications?notice=input');
  }
  const result = await api('/api/v1/notifications/preferences', { channel, enabled: enabled === 'true' });
  const notice = ({ 204: 'updated', 401: 'login', 403: 'forbidden', 409: 'conflict' } as Record<number, string>)[result.status] || 'unavailable';
  redirect(`/booking/notifications?notice=${notice}`);
}

export default async function Notifications({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const result = await api<Preference[]>('/api/v1/notifications/preferences');
  return <main id="main">
    <BookingNav signedIn={result.status !== 401} />
    <h1>Booking notifications</h1>
    {value(params, 'notice') === 'updated' ? <p role="status">Notification preference updated.</p>
      : <Notice notice={value(params, 'notice')} />}
    {result.status === 401 ? <SignIn next="/booking/notifications" />
      : result.status === 403 ? <p>Create a booking account in the patient portal to manage notifications.</p>
      : result.data ? <>
        <p>Opt in to booking updates and reminders on a verified contact. Messages ask you to check the portal for details.</p>
        <div className="cards">{result.data.map(preference => <section key={preference.channel} className="card">
          <h2>{preference.channel === 'EMAIL' ? 'Email' : 'SMS'}</h2>
          <p>{preference.enabled ? 'Opted in' : 'Opted out'}</p>
          {preference.enabled || preference.available ? <form action={update}>
            <input type="hidden" name="channel" value={preference.channel} />
            <input type="hidden" name="enabled" value={String(!preference.enabled)} />
            <button>{preference.enabled ? 'Opt out' : 'Opt in'}</button>
          </form> : <p>This channel requires an available service and a verified contact.</p>}
        </section>)}</div>
      </> : <Notice notice="unavailable" />}
  </main>;
}
