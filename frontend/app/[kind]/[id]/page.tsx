import Link from 'next/link';
import { notFound } from 'next/navigation';
import { bookingMode, date, discovery, identifier, Listing, Params, SearchPage, value } from '../../discovery';
import { AidLabel, ListingCard, MapView, PriceLabel } from '../../listing';
import { pilotStatus, PilotStatus } from '../../pilot-status';
import { timeLabel } from '../../booking/api';
import { statusLabel } from '../../booking/components';

type External = { bookingUrl: string | null; windows: { startsAt: string; endsAt: string }[] };
type Reviews = { topic: string; experience: string; responses: number }[];

const groupKeys = { facilities: 'facilityId', practitioners: 'practitionerId', services: 'serviceId' } as const;

export default async function Profile({ params, searchParams }: {
  params: Promise<{ kind: string; id: string }>; searchParams: Promise<Params>;
}) {
  const { kind, id } = await params;
  if (!identifier.test(id)) notFound();
  if (kind === 'offerings') {
    const journey = value(await searchParams, 'journey');
    const path = `/api/v1/service-offerings/${id}${identifier.test(journey) ? `?journey=${journey}` : ''}`;
    const [result, status, external, reviews] = await Promise.all([
      discovery<Listing>(path), pilotStatus(), discovery<External>(`/api/v1/commercial/external/${id}`),
      discovery<Reviews>(`/api/v1/commercial/reviews/${id}`),
    ]);
    if (result.status === 404) notFound();
    return result.data ? <Offering item={result.data} status={status} external={external.data} reviews={reviews.data} /> : <Unavailable />;
  }
  if (!Object.hasOwn(groupKeys, kind)) notFound();
  const key = groupKeys[kind as keyof typeof groupKeys];
  const after = value(await searchParams, 'after');
  if (after && !/^[A-Za-z0-9_-]{22}$/.test(after)) notFound();
  const query = new URLSearchParams({ [key]: id });
  if (after) query.set('after', after);
  const { data } = await discovery<SearchPage>(`/api/v1/search?${query}`);
  if (!data) return <Unavailable />;
  if (!data.results.length && !after) notFound();
  const o = data.results[0]?.offering;
  const title = kind === 'facilities' ? o?.facilityName : kind === 'practitioners' ? o?.practitionerName : o?.serviceName;
  return <main id="main">
    <Link href="/">Search the directory</Link>
    <h1>{title || 'Listings'}</h1>
    {kind === 'facilities' && o && <p>{o.address || o.locality}, {o.province}</p>}
    <h2>Published offerings</h2>
    {data.results.length === 0 && <p>No more listings.</p>}
    <div className="cards">{data.results.map(item => <ListingCard key={item.offering.id} item={item} />)}</div>
    <nav className="actions" aria-label="Profile pages">
      {after && <Link href={`/${kind}/${id}`}>First page</Link>}
      {data.next && <Link href={`/${kind}/${id}?after=${data.next}`}>Next page</Link>}
    </nav>
  </main>;
}

function Unavailable() {
  return <main id="main"><h1>Directory temporarily unavailable</h1><Link href="/">Return to search</Link></main>;
}

function Offering({ item, status, external, reviews }: { item: Listing; status?: PilotStatus; external?: External; reviews?: Reviews }) {
  const { offering: o } = item;
  const externalUrl = external?.bookingUrl?.startsWith('https://') ? external.bookingUrl : null;
  return <main id="main">
    <Link href="/">Search the directory</Link>
    <h1>{o.serviceName} at {o.facilityName}</h1>
    <p>{o.address && `${o.address} · `}{o.locality}, {o.province}
      {o.districts.length > 0 && ` · ${o.districts.join(', ')}`}</p>
    <nav className="actions" aria-label="Related profiles">
      <Link href={`/facilities/${o.facilityId}`}>Facility profile</Link>
      {o.practitionerId && <Link href={`/practitioners/${o.practitionerId}`}>{o.practitionerName ?? 'Practitioner profile'}</Link>}
      <Link href={`/services/${o.serviceId}`}>Other {o.serviceName} offerings</Link>
    </nav>
    <div className="card">
      <h2>Service details</h2>
      <dl>
        <dt>Appointments</dt><dd>{bookingMode(o.bookingMode)}. Availability is confirmed by the provider.</dd>
        <dt>Public contact</dt><dd>{o.publicContact || 'Unavailable'}</dd>
        <dt>Specialties</dt><dd>{o.specialties.join(', ') || 'Unreported'}</dd>
        <dt>Accessibility</dt><dd>{o.accessibility.join(', ') || 'Unreported'}</dd>
        <dt>Languages and age groups</dt><dd>{o.languages.join(', ') || 'Languages unreported'} · {o.ageGroups.join(', ') || 'Age groups unreported'}</dd>
        <dt>Modality</dt><dd>{o.modality || 'Unreported'}</dd>
        <dt>Referral required</dt><dd>{answer(o.referralRequired)}</dd>
        <dt>Outreach</dt><dd>{answer(o.outreach)}</dd>
        <dt>Registration check</dt><dd>{item.registrationFreshness.toLowerCase()}
          {o.registrationCheckedAt && ` · ${date(o.registrationCheckedAt)}`}</dd>
        <dt>Published</dt><dd>{date(o.publishedAt)} · {o.sourceName}</dd>
      </dl>
      {externalUrl ? <div>
        <h3>Provider calendar</h3>
        {external?.windows.length ? <ul>{external.windows.slice(0, 5).map(window => <li key={`${window.startsAt}-${window.endsAt}`}>
          {timeLabel(window.startsAt)}</li>)}</ul> : <p>No upcoming times reported.</p>}
        <p>The provider confirms availability and reservations on its booking site.</p>
        <a href={externalUrl} rel="noreferrer">Continue to provider booking site</a>
      </div> : status?.booking && o.bookingMode === 'REQUEST' && <Link href={`/booking/request/${o.id}`}>Request an appointment</Link>}
      {status?.phase === 'DEVELOPMENT' && o.bookingMode === 'LIVE' && <Link href={`/booking/request/${o.id}`}>Check booking options</Link>}
      {!status?.booking && !externalUrl && <p>New requests are closed. <Link href="/status">Check service status</Link>.</p>}
    </div>
    <h2>Prices</h2>
    {item.prices.length ? <ul>{item.prices.map((entry, index) => <li key={index}><PriceLabel entry={entry} /></li>)}</ul>
      : <p>Prices unavailable. Ask the provider for a quote.</p>}
    <h2>Medical aid</h2>
    {item.aid.length ? <ul>{item.aid.map(entry => <li key={entry.aid.planId}><AidLabel entry={entry} /></li>)}</ul>
      : <p>No plans reported.</p>}
    <p>Confirm coverage and possible shortfalls with the provider and your medical aid society.</p>
    <p><Link href={`/booking/correction?offering=${o.id}`}>Report a listing issue</Link></p>
    {!!reviews?.length && <section>
      <h2>Patient experience</h2>
      <ul>{reviews.map(row => <li key={`${row.topic}-${row.experience}`}>
        {statusLabel(row.topic)} · {statusLabel(row.experience)} · {row.responses} moderated responses</li>)}</ul>
    </section>}
    {status?.maps && <MapView items={[item]} />}
  </main>;
}

function answer(value: boolean | null) {
  return value === null ? 'Unreported' : value ? 'Yes' : 'No';
}
