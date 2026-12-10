import Link from 'next/link';
import { Aid, bookingMode, date, Listing, Price } from './discovery';
import MapFrame from './map-frame';

export function PriceLabel({ entry }: { entry: Price }) {
  const { price } = entry;
  return <>{price.currency} {price.amount.toLocaleString('en-ZW', { maximumFractionDigits: 4 })} ({price.priceKind.toLowerCase()})
    {' · '}{price.feeType.toLowerCase().replaceAll('_', ' ')} fee
    {' · effective '}{date(price.validFrom)}{' · checked '}{date(price.verifiedAt)}{' · '}{entry.freshness.toLowerCase()}
    {' · '}{price.sourceName}</>;
}

export function AidLabel({ entry }: { entry: Aid }) {
  const { aid } = entry;
  const acceptance = ({ FULL: 'Accepted', PARTIAL: 'Partially accepted', UNKNOWN: 'Acceptance unknown',
    NOT_ACCEPTED: 'Not accepted' } as Record<string, string>)[aid.acceptance] ?? 'Acceptance unknown';
  return <>{aid.societyName} · {aid.planName} · {acceptance}
    {aid.directBilling === true ? ' · direct billing reported' : ''}
    {' · checked '}{date(aid.verifiedAt)}{' · '}{entry.freshness.toLowerCase()}{' · '}{aid.sourceName}</>;
}

export function ListingCard({ item, select = false, journey }: { item: Listing; select?: boolean; journey?: string | null }) {
  const { offering: o } = item;
  return <article className="card">
    <h3><Link prefetch={journey ? false : undefined} href={`/offerings/${o.id}${journey ? `?journey=${journey}` : ''}`}>
      {o.serviceName} at {o.facilityName}</Link></h3>
    <p>{o.practitionerName && <>{o.practitionerId
      ? <Link href={`/practitioners/${o.practitionerId}`}>{o.practitionerName}</Link> : o.practitionerName}{' · '}</>}
      {o.locality}, {o.province}</p>
    <p>{bookingMode(o.bookingMode)}{o.distanceKm !== null && ` · ${o.distanceKm.toFixed(1)} km`}</p>
    <p>Registration check: {item.registrationFreshness.toLowerCase()}{o.registrationCheckedAt && ` · ${date(o.registrationCheckedAt)}`}.
      {' '}Published {date(o.publishedAt)} by ZIMEDIS using {o.sourceName}.</p>
    {item.prices.length > 0 ? <p><PriceLabel entry={item.prices[0]} /></p> : <p>Price unavailable.</p>}
    {select && <label className="check"><input name="offering" type="checkbox" value={o.id} />
      Compare {o.serviceName} at {o.facilityName}{o.practitionerName && ` with ${o.practitionerName}`}</label>}
  </article>;
}

export function MapView({ items }: { items: Listing[] }) {
  const locations = items.flatMap(({ offering: o }) =>
    o.latitude === null || o.longitude === null ? [] : [{ ...o, lat: o.latitude, lng: o.longitude }]);
  return <section aria-labelledby="map-heading">
    <h2 id="map-heading">Map locations</h2>
    {locations.length === 0 && <p>No map coordinates for these listings. See the location details in the list.</p>}
    {locations.map(o => {
      const bounds = [Math.max(-180, o.lng - 0.02), Math.max(-85, o.lat - 0.015),
        Math.min(180, o.lng + 0.02), Math.min(85, o.lat + 0.015)];
      const params = new URLSearchParams({ bbox: bounds.join(','), layer: 'mapnik', marker: `${o.lat},${o.lng}` });
      return <details key={o.id}>
        <summary>{o.facilityName} · {o.locality}, {o.province}</summary>
        <p>{o.address ?? 'Street address unavailable.'}{' '}
          <a href={`https://www.openstreetmap.org/?mlat=${o.lat}&mlon=${o.lng}#map=15/${o.lat}/${o.lng}`}>Open in OpenStreetMap</a>
        </p>
        <MapFrame title={`Map of ${o.facilityName}`} source={`https://www.openstreetmap.org/export/embed.html?${params}`} />
      </details>;
    })}
  </section>;
}
