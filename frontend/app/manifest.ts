import type { MetadataRoute } from 'next';

export default function manifest(): MetadataRoute.Manifest {
  return {
    name: 'ZIMEDIS healthcare directory', short_name: 'ZIMEDIS', start_url: '/',
    display: 'standalone', background_color: '#f5f8f6', theme_color: '#124c3a',
    icons: [{ src: '/icon', sizes: '512x512', type: 'image/png' },
      { src: '/icons/192', sizes: '192x192', type: 'image/png' }],
  };
}
