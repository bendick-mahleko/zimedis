import Link from 'next/link';
import { discovery, Params, SearchPage, value } from './discovery';
import { ListingCard, MapView } from './listing';
import { PilotBanner, pilotStatus } from './pilot-status';

const basic = [
  ['q', 'Service, provider, or place'], ['province', 'Province'], ['district', 'District'], ['specialty', 'Specialty'],
];
const advanced = [
  ['locality', 'Locality'], ['facility', 'Facility'], ['practitioner', 'Practitioner'], ['service', 'Service'],
  ['aidPlan', 'Medical aid plan'], ['ownership', 'Ownership'], ['language', 'Language'],
  ['ageGroup', 'Age group'], ['accessibility', 'Accessibility feature'], ['modality', 'Modality'],
];
const options: [string, string, [string, string][]][] = [
  ['bookingMode', 'Appointment mode', [['CONTACT_ONLY', 'Contact only'], ['REQUEST', 'Request'], ['LIVE', 'Live listing']]],
  ['referral', 'Referral required', [['true', 'Yes'], ['false', 'No']]],
  ['outreach', 'Outreach', [['true', 'Yes'], ['false', 'No']]],
];
const keys = [...basic, ...advanced, ...options].map(([key]) => key)
  .concat(['currency', 'maxFee', 'feeType', 'latitude', 'longitude', 'radiusKm', 'verified', 'after']);
const comparisonKeys = ['currency', 'feeType', 'aidPlan', 'latitude', 'longitude', 'verified'];

export default async function Home({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const status = await pilotStatus();
  if (!status?.directory) return <main id="main"><h1>Find healthcare in Zimbabwe</h1><PilotBanner status={status} />
    <p><Link href="/booking">Review existing appointments</Link></p></main>;
  const query = new URLSearchParams();
  for (const key of keys) {
    if (!status.maps && ['latitude', 'longitude', 'radiusKm'].includes(key)) continue;
    const selected = value(params, key);
    if (selected) query.set(key, selected);
  }
  const map = status.maps && value(params, 'view') === 'map';
  const searchApi = new URLSearchParams(query);
  if (value(params, 'run') === '1' && !query.has('after')) searchApi.set('measure', 'true');
  const result = await discovery<SearchPage>(`/api/v1/search?${searchApi}`);
  const mapQuery = new URLSearchParams(query);
  mapQuery.set('view', 'map');
  const next = new URLSearchParams(map ? mapQuery : query);
  const reset = new URLSearchParams(map ? mapQuery : query);
  reset.delete('after');
  if (result.data?.next) next.set('after', result.data.next);

  return <main id="main">
    <header className="hero"><h1>Find healthcare in Zimbabwe</h1>
      <p>Search providers and facilities by location, specialty, price, or medical aid.</p></header>
    {status.phase !== 'DEVELOPMENT' && <PilotBanner status={status} />}
    <form action="/" method="get" className="card filters" aria-label="Search filters">
      <input type="hidden" name="run" value="1" />
      {map && <input type="hidden" name="view" value="map" />}
      <div className="grid">{basic.map(([key, label]) => <label key={key}>{label}
        <input type="text" name={key} defaultValue={value(params, key)} maxLength={120} /></label>)}</div>
      <details open={advanced.some(([key]) => Boolean(value(params, key))) || options.some(([key]) => Boolean(value(params, key)))
          || ['maxFee', 'latitude', 'longitude', 'radiusKm'].some(key => Boolean(value(params, key))) || value(params, 'verified') === 'true'}>
        <summary>More filters</summary>
        <div className="grid">{advanced.map(([key, label]) => <label key={key}>{label}
          <input type="text" name={key} defaultValue={value(params, key)} maxLength={120} /></label>)}
          {options.map(([key, label, entries]) => <label key={key}>{label}
            <select name={key} defaultValue={value(params, key)}><option value="">Any</option>
              {entries.map(([id, name]) => <option value={id} key={id}>{name}</option>)}</select></label>)}
          <label>Maximum fee <input name="maxFee" type="number" min="0" step="0.0001" defaultValue={value(params, 'maxFee')} /></label>
          <label>Currency <select name="currency" defaultValue={value(params, 'currency') || 'USD'}>
            <option>USD</option><option>ZWG</option></select></label>
          <label>Fee type <select name="feeType" defaultValue={value(params, 'feeType') || 'INITIAL'}>
            <option value="INITIAL">Initial</option><option value="FOLLOW_UP">Follow-up</option></select></label>
        </div>
        {status.maps && <fieldset><legend>Distance from coordinates (optional)</legend>
          <p>Enter coordinates manually or leave them blank to search by place.</p>
          <div className="grid">
            <label>Latitude <input type="number" step="any" name="latitude" min="-90" max="90" defaultValue={value(params, 'latitude')} /></label>
            <label>Longitude <input type="number" step="any" name="longitude" min="-180" max="180" defaultValue={value(params, 'longitude')} /></label>
            <label>Radius (km) <input type="number" step="any" name="radiusKm" min="0.001" max="500" defaultValue={value(params, 'radiusKm')} /></label>
          </div>
        </fieldset>}
        <label className="check"><input type="checkbox" name="verified" value="true"
          defaultChecked={value(params, 'verified') === 'true'} /> Current registration checks only</label>
      </details>
      <div className="actions"><button type="submit">Search</button><Link href="/">Clear filters</Link></div>
    </form>

    <section aria-labelledby="results"><h2 id="results">Results</h2>
      {!result.data && <p role="status">{result.status === 400
        ? 'Check your filters. A radius requires both coordinates, and maximum fees support up to four decimal places.'
        : 'The directory is temporarily unavailable. Try again shortly.'}</p>}
      {result.data && result.data.results.length === 0 && <div>
        <p>No published listings match. Try removing a filter or using a shorter search term.</p>
        <div className="actions">
          {query.has('province') && <Link prefetch={false} href={`/?${new URLSearchParams({ province: query.get('province') ?? '', run: '1' })}`}>
            Search all listings in {query.get('province')}</Link>}
          <Link href="/">Show all listings</Link>
        </div>
      </div>}
      {result.data && result.data.results.length > 0 && <>
        {status.maps && <nav className="actions" aria-label="Result views">
          <Link href={`/?${query}#results`} aria-current={!map ? 'page' : undefined}>List view</Link>
          <Link href={`/?${mapQuery}#results`} aria-current={map ? 'page' : undefined}>Map and list view</Link>
        </nav>}
        {map && <MapView items={result.data.results} />}
        <form action="/compare" method="get">
          <p>Select two to four offerings for the same service.</p>
          {comparisonKeys.map(key => <input key={key} type="hidden" name={key} value={value(params, key)} />)}
          <div className="cards">{result.data.results.map(item =>
            <ListingCard key={item.offering.id} item={item} journey={result.data?.journey} select />)}</div>
          <button type="submit">Compare selected offerings</button>
        </form>
        <p className="muted">Directory read {new Intl.DateTimeFormat('en-ZW', { dateStyle: 'medium', timeStyle: 'short',
          timeZone: 'Africa/Harare' }).format(new Date(result.data.retrievedAt))}. Check each listing for source and freshness.</p>
      </>}
      <nav className="actions" aria-label="Result pages">
        {query.has('after') && <Link href={`/?${reset}#results`}>First page</Link>}
        {result.data?.next && <Link href={`/?${next}#results`}>Next page</Link>}
      </nav>
    </section>
  </main>;
}
