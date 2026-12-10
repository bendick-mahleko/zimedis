import { ImageResponse } from 'next/og';

export const dynamic = 'force-static';

export function GET() {
  return new ImageResponse(
    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', width: '100%', height: '100%',
      background: '#124c3a', color: '#ffffff', fontSize: 106, fontWeight: 700 }}>Z</div>,
    { width: 192, height: 192 },
  );
}
