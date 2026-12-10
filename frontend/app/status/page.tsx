import Link from 'next/link';
import { pilotLabel, pilotStatus } from '../pilot-status';

export default async function StatusPage() {
  const status = await pilotStatus();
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
    <p><Link href="/booking">Review existing appointments</Link></p>
    <h2>Pilot scope</h2>
    <p>The pilot covers approved facilities in Harare and Bulawayo and selected locations in Manicaland.
      Listings for Mutare, Chipinge and Checheche appear as providers and their information are approved.</p>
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
