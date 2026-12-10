import { accessToken } from './session';

export type Account = { id: string | null; consentVersion: string | null; requiredConsentVersion: string };
export type Delegation = { patientId: string; caregiverId: string; expiresAt: string; revokedAt: string | null };
export type Offer = { id: string; serviceName: string; facilityName: string; mode: string; requestable: boolean;
  policyVersion: number; terms: string };
export type Slot = { id: string; startsAt: string; endsAt: string };
export type Appointment = {
  id: string; patientId: string; offeringId: string; facilityId: string; facilityName: string; serviceName: string;
  status: string; preferredStart: string; alternativeStart: string | null; expiresAt: string; slotId: string | null;
  holdUntil: string | null; replacementUntil: string | null; version: number; policyVersion: number;
};
export type Page = { appointments: Appointment[]; next: string | null };
export type Detail = { appointment: Appointment; terms: string; history: { action: string; status: string; occurredAt: string }[] };

export async function booking<T>(path: string, body?: unknown, requestKey?: string): Promise<{ data?: T; status: number }> {
  return api<T>(`/api/v1/booking${path}`, body, requestKey);
}

export async function api<T>(path: string, body?: unknown, requestKey?: string): Promise<{ data?: T; status: number }> {
  const token = await accessToken();
  if (!token) return { status: 401 };
  const headers: Record<string, string> = { Authorization: `Bearer ${token}` };
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (requestKey) headers['Idempotency-Key'] = requestKey;
  try {
    const response = await fetch(new URL(path, process.env.ZIMEDIS_API_URL || 'http://127.0.0.1:8080'), {
      method: body === undefined ? 'GET' : 'POST', body: body === undefined ? undefined : JSON.stringify(body),
      cache: 'no-store', signal: AbortSignal.timeout(6000), headers,
    });
    if (!response.ok || response.status === 204) return { status: response.status };
    return { data: await response.json() as T, status: response.status };
  } catch {
    return { status: 503 };
  }
}

export function timeLabel(instant: string) {
  return new Intl.DateTimeFormat('en-ZW', { dateStyle: 'medium', timeStyle: 'short',
    timeZone: 'Africa/Harare' }).format(new Date(instant)) + ' CAT';
}
