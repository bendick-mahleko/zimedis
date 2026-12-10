import Link from 'next/link';

export default function NotFound() {
  return <main id="main">
    <h1>Listing unavailable</h1>
    <p>The listing may have been withdrawn or moved.</p>
    <Link href="/">Search the directory</Link>
  </main>;
}
