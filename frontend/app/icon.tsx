import { ImageResponse } from 'next/og';

export const size = { width: 512, height: 512 };
export const contentType = 'image/png';

export default function Icon() {
  return new ImageResponse(
    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', width: '100%', height: '100%',
      background: '#124c3a', color: '#ffffff', fontSize: 280, fontWeight: 700 }}>Z</div>,
    size,
  );
}
