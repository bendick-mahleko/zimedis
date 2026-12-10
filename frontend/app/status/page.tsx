import Link from 'next/link';
import { bulletin } from '../assurance';
import { timeLabel } from '../booking/api';
import { statusLabel } from '../booking/components';
import { pilotLabel, pilotStatus } from '../pilot-status';

export default async function StatusPage() {
  const [status, updates] = await Promise.all([pilotStatus(), bulletin()]);
  return <main id="main">
    <h1>Service status</h1>
    <p className="card" role="status">{pilotLabel(status)}</p>
    <dl className="card">
      <dt>Public directory</dt><dd>{status ? status.directory ? 'Available' : 'Closed' : 'Unknown'}</dd>
      <dt>Appointment requests</dt><dd>{status ? status.booking ? 'Available for eligible offerings' : 'New requests closed' : 'Unknown'}</dd>
      <dt>Map features</dt><dd>{status ? status.maps ? 'Available where coordinates are published' : 'Off' : 'Unknown'}</dd>
      <dt>Provider applications</dt><dd>{status ? status.onboarding ? 'Open for eligible facility staff' : 'Closed' : 'Unknown'}</dd>
      <dt>Booking messages</dt><dd>{status ? status.messaging ? 'Enabled for eligible opt-ins, subject to channel availability' : 'Paused' : 'Unknown'}</dd>
    </dl>
    <nav className="actions" aria-label="Service help"><Link href="/booking">Review existing appointments</Link><Link href="/support">Support</Link></nav>
    <h2>Participating areas</h2>
    <p>The original pilot covers approved facilities in Harare and Bulawayo and selected locations in Manicaland.
      Listings for Mutare, Chipinge and Checheche appear as providers and their information are approved.</p>
    {!!updates?.provinces.length && <p>Open province expansions include {updates.provinces.join(', ')}.</p>}
    <h2>Incident updates</h2>
    {updates ? updates.incidents.length ? updates.incidents.map(incident => <article className="card" key={incident.id}>
      <h3>{incident.title}</h3>
      <p>{statusLabel(incident.service)} · {statusLabel(incident.state)} · {timeLabel(incident.updated_at)}</p>
      <p>{incident.message}</p>
    </article>) : <p>No public incident updates.</p> : <p>Incident updates are temporarily unavailable.</p>}
    {updates && <section><h2>Release notes</h2>
      <p>Active comparison policy version {updates.rankingVersion}</p>
      {updates.releases.length ? <ul>{updates.releases.map(release => <li key={release.version}>
        <strong>{release.version}</strong> · {timeLabel(release.published_at)} · {release.summary}
      </li>)}</ul> : <p>No release notes have been published.</p>}
    </section>}
    <h2>Using the directory</h2>
    <ul>
      <li>Check the source, publication date and registration freshness on each listing.</li>
      <li>A request is pending until the provider confirms it. Check the appointment record for its current status.</li>
      <li>Ask the provider and your medical aid society to confirm benefits and shortfalls. Listed acceptance does not guarantee coverage.</li>
      <li>Quotes have a currency, fee type and effective date. Estimates and starting prices can differ from the final bill.</li>
      <li>ZIMEDIS does not provide emergency triage or dispatch. If this is an emergency, use your local emergency services.</li>
    </ul>
  </main>;
}
