import { notFound } from 'next/navigation';
import { identifier, Params, value } from '../../../../discovery';
import { addSlot } from '../../../actions';
import { booking, Offer, Page, Slot, timeLabel } from '../../../api';
import { BookingNav, Notice, SignIn } from '../../../components';

export default async function Schedule({ params, searchParams }: {
  params: Promise<{ id: string }>; searchParams: Promise<Params>;
}) {
  const { id } = await params;
  if (!identifier.test(id)) notFound();
  const queue = await booking<Page>('/provider/appointments');
  const path = `/booking/provider/schedule/${id}`;
  const query = await searchParams;
  const offer = queue.data ? (await booking<Offer>(`/offerings/${id}`)).data : undefined;
  const live = offer?.mode === 'LIVE' && offer.requestable;
  const slots = live ? (await booking<Slot[]>(`/offerings/${id}/slots`)).data : undefined;
  return <main id="main">
    <BookingNav signedIn={queue.status !== 401} />
    <h1>Manage appointment slots</h1>
    <Notice notice={value(query, 'notice')} />
    {queue.status === 401 || queue.status === 403 ? <SignIn next={path} provider /> : !live
      ? <p>Live scheduling is unavailable for this offering.</p> : <>
        <h2>{offer.serviceName} at {offer.facilityName}</h2>
        <form action={addSlot} className="card">
          <input type="hidden" name="offeringId" value={id} />
          <div className="grid">
            <label>Start in Zimbabwe time <input name="start" type="datetime-local" required /></label>
            <label>End in Zimbabwe time <input name="end" type="datetime-local" required /></label>
            <label>Capacity <input name="capacity" type="number" min="1" max="100" step="1" required /></label>
          </div>
          <button>Add slot</button>
        </form>
        <h2>Times with remaining capacity</h2>
        {slots?.length ? <ul>{slots.map(slot => <li key={slot.id}>{timeLabel(slot.startsAt)} to {timeLabel(slot.endsAt)}</li>)}</ul>
          : <p>No slots with remaining capacity.</p>}
      </>}
  </main>;
}
