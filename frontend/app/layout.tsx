import type { Metadata } from 'next';
import Link from 'next/link';
import './styles.css';

export const metadata: Metadata = { title: 'ZIMEDIS', description: 'Healthcare discovery in Zimbabwe', referrer: 'no-referrer' };

export default function RootLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  return <html lang="en"><body>
    <a className="skip" href="#main">Skip to content</a>
    <header className="top"><Link href="/">ZIMEDIS</Link><Link href="/booking">Appointments</Link><Link href="/status">Service status</Link></header>
    {children}
  </body></html>;
}
