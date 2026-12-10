'use server';

import { redirect } from 'next/navigation';
import { identifier } from '../discovery';
import { booking, type Appointment } from './api';
import { appOrigin, bookingPath, clearSession, clientId, oidc } from './session';

function field(data: FormData, key: string) {
  const value = data.get(key);
  return typeof value === 'string' ? value.trim() : '';
}

function uuid(data: FormData, key: string) {
  const value = field(data, key);
  return identifier.test(value) ? value : null;
}

function harareTime(data: FormData, key: string) {
  const value = field(data, key);
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(value)) return null;
  const parsed = new Date(value + ':00+02:00');
  if (!Number.isFinite(parsed.getTime())) return null;
  const local = new Date(parsed.getTime() + 2 * 3600_000).toISOString().slice(0, 16);
  return local === value ? parsed.toISOString() : null;
}

function result(path: string, status: number, success: string, retry?: string) {
  const notice = status >= 200 && status < 300 ? success
    : ({ 400: 'input', 401: 'login', 403: 'forbidden', 404: 'missing', 409: 'conflict' } as Record<number, string>)[status]
        ?? 'unavailable';
  const query = new URLSearchParams({ notice });
  if (retry && notice === 'unavailable') query.set('retry', retry);
  redirect(`${path}${path.includes('?') ? '&' : '?'}${query}`);
}

function portal(data: FormData) {
  const resume = bookingPath(field(data, 'resume'));
  return resume === '/booking' ? '/booking' : `/booking?resume=${encodeURIComponent(resume)}`;
}

export async function register(data: FormData) {
  result(portal(data), (await booking('/account', {})).status, 'registered');
}

export async function consent(data: FormData) {
  result(portal(data), (await booking('/consent', { version: field(data, 'version'),
    accepted: field(data, 'accepted') === 'true' })).status, 'consent');
}

export async function grant(data: FormData) {
  const caregiverId = uuid(data, 'caregiverId');
  const expiresAt = harareTime(data, 'expiresAt');
  if (!caregiverId || !expiresAt) result('/booking', 400, '');
  result('/booking', (await booking('/delegations', { caregiverId, expiresAt })).status, 'delegation');
}

export async function revoke(data: FormData) {
  const caregiver = uuid(data, 'caregiverId');
  if (!caregiver) return result('/booking', 400, '');
  result('/booking', (await booking(`/delegations/${caregiver}/revoke`, {})).status, 'revoked');
}

export async function request(data: FormData) {
  const offeringId = uuid(data, 'offeringId');
  const key = uuid(data, 'requestKey');
  if (!offeringId) return result('/booking', 400, '');
  const path = `/booking/request/${offeringId}`;
  const patient = field(data, 'patientId');
  const patientId = uuid(data, 'patientId');
  const slotId = uuid(data, 'slotId');
  const preferredStart = harareTime(data, 'start');
  const policyVersion = Number(field(data, 'policyVersion'));
  if (!key || (patient && !patientId) || (!slotId && !preferredStart) || !Number.isSafeInteger(policyVersion)
    || policyVersion < 1 || field(data, 'acknowledge') !== 'yes') return result(path, 400, '');
  const response = await booking<Appointment>('/appointments', { offeringId, patientId, preferredStart, slotId, policyVersion }, key);
  if (response.data) redirect(`/booking/appointments/${response.data.id}`);
  result(path, response.status, '', key);
}

export async function changeAppointment(data: FormData) {
  const id = uuid(data, 'id');
  const provider = field(data, 'provider') === 'true';
  const home = provider ? '/booking/provider' : '/booking';
  if (!id) return result(home, 400, '');
  const path = `/booking/appointments/${id}${provider ? '?provider=true' : ''}`;
  const action = field(data, 'action');
  const version = Number(field(data, 'version'));
  if (!action || !/^\d+$/.test(field(data, 'version')) || !Number.isSafeInteger(version)) return result(path, 400, '');
  const response = await booking(`/appointments/${id}/${provider ? 'provider-action' : 'patient-action'}`, {
    action, version, start: harareTime(data, 'start'), slotId: uuid(data, 'slotId'),
  });
  result(path, response.status, 'updated');
}

export async function addSlot(data: FormData) {
  const id = uuid(data, 'offeringId');
  if (!id) return result('/booking/provider', 400, '');
  const path = `/booking/provider/schedule/${id}`;
  const capacity = Number(field(data, 'capacity'));
  const startsAt = harareTime(data, 'start');
  const endsAt = harareTime(data, 'end');
  if (!startsAt || !endsAt || !Number.isInteger(capacity)) return result(path, 400, '');
  result(path, (await booking(`/offerings/${id}/slots`, { startsAt, endsAt, capacity })).status, 'slot');
}

export async function signOut() {
  await clearSession();
  const logout = new URL(oidc() + '/protocol/openid-connect/logout');
  logout.search = new URLSearchParams({ client_id: clientId, post_logout_redirect_uri: appOrigin() + '/booking' }).toString();
  redirect(logout.toString());
}
