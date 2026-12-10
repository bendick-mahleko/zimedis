import type { Metadata } from 'next';

export const metadata: Metadata = { title: 'ZIMEDIS', description: 'Healthcare discovery in Zimbabwe' };

export default function RootLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  return <html lang="en"><body>{children}</body></html>;
}
