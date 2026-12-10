import Link from 'next/link';

export default function SupportPage() {
  return <main id="main">
    <Link href="/">Directory</Link>
    <h1>Support</h1>
    <section className="card"><h2>Service availability</h2>
      <p>Check ongoing incidents, participating areas and recent changes on the <Link href="/status">service status page</Link>.</p>
    </section>
    <section className="card"><h2>Listings, fees and coverage</h2>
      <p>Each offering shows who supplied its public information and when it was checked. To report an issue, open the offering and choose
        <strong> Report a listing issue</strong>. Confirm current fees and medical aid benefits with the provider and your medical aid society.</p>
    </section>
    <section className="card"><h2>Appointments and privacy</h2>
      <p>Review appointment confirmations and provider responses in the <Link href="/booking">patient portal</Link>. Request access, correction,
        restriction or deletion through <Link href="/booking/privacy">Privacy requests</Link>.</p>
      <p>For urgent medical help, contact local emergency services or a healthcare professional directly.</p>
    </section>
    <section className="card"><h2>Comparison policy</h2>
      <p>Comparisons display the active policy version and each score component. Unavailable inputs are shown as missing.
        Default weights cover availability, price, distance, medical aid and accessibility. Provider payments and patient reviews have zero ranking weight.</p>
    </section>
  </main>;
}
