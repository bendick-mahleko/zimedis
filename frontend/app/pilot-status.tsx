import Link from 'next/link';
import { discovery } from './discovery';

export type PilotStatus = { phase: string; directory: boolean; booking: boolean; maps: boolean; onboarding: boolean; messaging: boolean };

export async function pilotStatus() {
  return (await discovery<PilotStatus>('/api/v1/pilot/status')).data;
}

export function pilotLabel(status: PilotStatus | undefined) {
  switch (status?.phase) {
    case 'DEVELOPMENT': return 'Development environment';
    case 'PREVIEW': return 'Pilot directory preview';
    case 'OPEN': return status.booking ? 'Pilot directory and requests open' : 'Pilot directory open, requests paused';
    case 'PAUSED': return 'Pilot paused';
    case 'PREPARATION': return 'Pilot in preparation';
    default: return 'Current status unavailable';
  }
}

export function PilotBanner({ status }: { status?: PilotStatus }) {
  return <p className="card" role="status">{pilotLabel(status)}.{' '}
    {status?.phase === 'OPEN' || status?.phase === 'PREVIEW'
      ? 'The directory covers participating providers in selected pilot locations. ' : ''}
    <Link href="/status">Service status and pilot scope</Link>
  </p>;
}
