import Link from 'next/link';
import { bookingMode, Comparison, date, discovery, identifier, Params, value } from '../discovery';
import { AidLabel, PriceLabel } from '../listing';

const defaults = { availability: 30, price: 25, distance: 20, aid: 15, accessibility: 10 };
const context = ['latitude', 'longitude', 'verified'];

export default async function Compare({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const selection = params.offering;
  const ids = Array.isArray(selection) ? selection : selection ? [selection] : [];
  const valid = ids.length >= 2 && ids.length <= 4 && new Set(ids.map(id => id.toLowerCase())).size === ids.length
    && ids.every(id => identifier.test(id));
  const formWeights = Object.entries(defaults).map(([key, defaultValue]) => [key, value(params, key) || String(defaultValue)] as const);
  const weights = Object.fromEntries(formWeights.map(([key, amount]) => [key, Number(amount)]));
  const validWeights = Object.values(weights).every(n => Number.isInteger(n) && n >= 0 && n <= 100)
    && Object.values(weights).reduce((a, b) => a + b, 0) === 100;
  const latitude = value(params, 'latitude');
  const longitude = value(params, 'longitude');
  const validCoordinates = (!latitude && !longitude) || (!!latitude && !!longitude &&
    Number.isFinite(Number(latitude)) && Number.isFinite(Number(longitude)));
  const result = valid && validWeights && validCoordinates ? await discovery<Comparison>('/api/v1/comparisons', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ offeringIds: ids, currency: value(params, 'currency'), feeType: value(params, 'feeType'),
      aidPlan: value(params, 'aidPlan'), latitude: latitude ? Number(latitude) : null,
      longitude: longitude ? Number(longitude) : null, verified: value(params, 'verified') === 'true', weights }),
  }) : undefined;
  return <main id="main">
    <Link href="/">Return to search</Link>
    <h1>Compare offerings</h1>
    {!valid && <p>Select two to four distinct offerings for the same service from the search results.</p>}
    {valid && <form method="get" action="/compare" className="card">
      {ids.map(id => <input type="hidden" name="offering" value={id} key={id} />)}
      {context.map(key => <input type="hidden" name={key} value={value(params, key)} key={key} />)}
      <div className="grid">
        <label>Medical aid plan <input name="aidPlan" maxLength={120} defaultValue={value(params, 'aidPlan')} /></label>
        <label>Currency <select name="currency" defaultValue={value(params, 'currency') || 'USD'}>
          <option>USD</option><option>ZWG</option></select></label>
        <label>Fee type <select name="feeType" defaultValue={value(params, 'feeType') || 'INITIAL'}>
          <option value="INITIAL">Initial</option><option value="FOLLOW_UP">Follow-up</option></select></label>
      </div>
      <details open={!validWeights}>
        <summary>Adjust ranking weights</summary><p>Enter whole percentages that add up to 100.</p>
        <div className="grid">{formWeights.map(([key, amount]) => <label key={key}>{key === 'aid' ? 'Medical aid' : key}
          <input name={key} type="number" min="0" max="100" step="1" defaultValue={amount} required /></label>)}</div>
      </details>
      <button type="submit">Update comparison</button>
    </form>}
    {!validWeights && <p role="status">Ranking weights must be whole percentages that add up to 100.</p>}
    {!validCoordinates && <p role="status">Distance requires valid latitude and longitude.</p>}
    {result && !result.data && <p role="status">{result.status === 422 ? 'Select offerings for the same service that meet your registration filter.'
      : result.status === 404 ? 'A selected offering is no longer available. Return to search to make a new selection.'
      : result.status === 400 ? 'Check your comparison options.' : 'Comparison is temporarily unavailable.'}</p>}
    {result?.data && <>
      <p>Ranking policy {result.data.policyVersion}. Missing or stale inputs earn zero points. Scores reflect the
        selected preferences and available data.</p>
      <p>Distance uses a 50 km scale. {result.data.priceUpperBound === null
        ? 'Price points are unavailable because this service has no configured price bound.'
        : `Price uses a scale up to ${value(params, 'currency') || 'USD'} ${result.data.priceUpperBound}.`}
        {' '}Live availability is unreported.</p>
      <div className="cards compare-cards">{result.data.results.map(({ listing, comparisonPrice, selectedAid, score }) => {
        const o = listing.offering;
        return <article className="card" key={o.id}>
          <h2><Link href={`/offerings/${o.id}`}>{o.facilityName}</Link></h2>
          <p>{o.practitionerName && `${o.practitionerName} · `}{o.serviceName} · {o.locality}</p>
          <p>Published {date(o.publishedAt)} · {o.sourceName}</p>
          <dl>
            <dt>Preference score</dt><dd>{score.total.toFixed(1)} / 100 ({score.known} of 5 inputs known)</dd>
            <dt>Price</dt><dd>{comparisonPrice ? <PriceLabel entry={comparisonPrice} /> : 'No price for this currency and fee type'}</dd>
            <dt>Medical aid</dt><dd>{selectedAid.length ? selectedAid.map((entry: typeof selectedAid[number]) =>
              <div key={entry.aid.planId}><AidLabel entry={entry} /></div>)
              : value(params, 'aidPlan') ? 'Selected plan unreported' : 'No plan selected'}</dd>
            <dt>Distance</dt><dd>{o.distanceKm === null ? 'Unavailable' : `${o.distanceKm.toFixed(1)} km`}</dd>
            <dt>Accessibility</dt><dd>{o.accessibility.join(', ') || 'Unreported'}</dd>
            <dt>Appointment mode</dt><dd>{bookingMode(o.bookingMode)}</dd>
          </dl>
          <details><summary>Score breakdown</summary><ul>{score.components.map(component =>
            <li key={component.label}>{component.label}: {component.points.toFixed(1)} / {component.weight}
              {!component.known && ' (insufficient data)'}</li>)}</ul></details>
        </article>;
      })}</div>
      <p>Medical aid acceptance can differ from coverage. Confirm fees and coverage directly.</p>
    </>}
  </main>;
}
