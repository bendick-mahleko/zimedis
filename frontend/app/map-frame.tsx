'use client';

import { useState } from 'react';

export default function MapFrame({ title, source }: { title: string; source: string }) {
  const [shown, show] = useState(false);
  return shown
    ? <iframe title={title} src={source} loading="lazy" referrerPolicy="no-referrer" />
    : <button type="button" className="secondary" onClick={() => show(true)}>Load OpenStreetMap for this location</button>;
}
