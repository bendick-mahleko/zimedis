import { redirect } from 'next/navigation';
import { identifier, Params, value } from '../../../discovery';
import { pilotStatus } from '../../../pilot-status';
import { api } from '../../api';
import { BookingNav, Notice, SignIn } from '../../components';

type Facility = { id: string; name: string; province_name: string; locality_name: string; application: string };

async function apply(data: FormData) {
  'use server';
  const id = String(data.get('id') || '');
  if (!identifier.test(id)) redirect('/booking/provider/pilot?notice=input');
  const result = await api(`/api/v1/pilot/provider/${id}`, {});
  const notice = ({ 204: 'updated', 401: 'login', 403: 'forbidden', 409: 'conflict' } as Record<number, string>)[result.status] || 'unavailable';
  redirect(`/booking/provider/pilot?notice=${notice}`);
}

export default async function ProviderPilot({ searchParams }: { searchParams: Promise<Params> }) {
  const query = await searchParams;
  const [pilot, facilities] = await Promise.all([pilotStatus(), api<Facility[]>('/api/v1/pilot/provider')]);
  return <main id="main">
    <BookingNav signedIn={facilities.status !== 401} />
    <h1>Pilot participation</h1>
    <p><a href="/booking/feedback?audience=provider">Give provider feedback</a></p>
    {value(query, 'notice') === 'updated' ? <p role="status">Pilot application recorded.</p> : <Notice notice={value(query, 'notice')} />}
    {!pilot?.onboarding && <p>New pilot applications are closed.</p>}
    {facilities.status === 401 || facilities.status === 403 ? <SignIn next="/booking/provider/pilot" provider />
      : facilities.data ? <>
        <p>Applications are reviewed before a facility or its listings can be included in the pilot.</p>
        {!facilities.data.length && <p>No eligible facilities were found for your staff membership.</p>}
        <div className="cards">{facilities.data.map(facility => <article className="card" key={facility.id}>
          <h2>{facility.name}</h2><p>{facility.locality_name}, {facility.province_name}</p>
          <p>Application: {facility.application.toLowerCase()}</p>
          {pilot?.onboarding && facility.application === 'UNSUBMITTED' && <form action={apply}>
            <input type="hidden" name="id" value={facility.id} /><button>Apply for the pilot</button>
          </form>}
        </article>)}</div>
      </> : <Notice notice="unavailable" />}
  </main>;
}
