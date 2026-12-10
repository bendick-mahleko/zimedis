import { createCipheriv, createDecipheriv, randomBytes } from 'node:crypto';
import { cookies } from 'next/headers';
import type { NextResponse } from 'next/server';

const SESSION = 'zimedis_booking';
const LOGIN = 'zimedis_login';
export const clientId = 'zimedis-web';

export function appOrigin() {
  const origin = new URL(process.env.ZIMEDIS_APP_ORIGIN || 'http://localhost:3000');
  if (origin.protocol !== 'https:' && !['localhost', '127.0.0.1'].includes(origin.hostname)) {
    throw new Error('Booking requires HTTPS outside local development');
  }
  return origin.origin;
}

export function oidc(internal = false) {
  const issuer = process.env.ZIMEDIS_OIDC_ISSUER || 'http://localhost:8081/realms/zimedis';
  return (internal ? process.env.ZIMEDIS_OIDC_INTERNAL_ISSUER || issuer : issuer).replace(/\/$/, '');
}

function key() {
  const key = Buffer.from(process.env.ZIMEDIS_SESSION_KEY || '', 'base64url');
  if (key.length !== 32) throw new Error('ZIMEDIS_SESSION_KEY must encode 32 random bytes');
  return key;
}

function seal(name: string, value: unknown) {
  const nonce = randomBytes(12);
  const cipher = createCipheriv('aes-256-gcm', key(), nonce);
  cipher.setAAD(Buffer.from(name));
  const encrypted = Buffer.concat([cipher.update(JSON.stringify(value), 'utf8'), cipher.final()]);
  return Buffer.concat([nonce, cipher.getAuthTag(), encrypted]).toString('base64url');
}

function unseal<T>(name: string, cookie: string | undefined): T | null {
  if (!cookie) return null;
  try {
    const bytes = Buffer.from(cookie, 'base64url');
    const decipher = createDecipheriv('aes-256-gcm', key(), bytes.subarray(0, 12));
    decipher.setAAD(Buffer.from(name));
    decipher.setAuthTag(bytes.subarray(12, 28));
    return JSON.parse(Buffer.concat([decipher.update(bytes.subarray(28)), decipher.final()]).toString()) as T;
  } catch {
    return null;
  }
}

function options(maxAge: number) {
  return { httpOnly: true, secure: appOrigin().startsWith('https:'), sameSite: 'lax' as const, path: '/', maxAge };
}

type Login = { state: string; verifier: string; next: string; expires: number };
type Session = { token: string; expires: number };

export function begin(response: NextResponse, flow: Omit<Login, 'expires'>) {
  response.cookies.set(LOGIN, seal(LOGIN, { ...flow, expires: Date.now() + 300_000 }), options(300));
}

export async function loginState() {
  const flow = unseal<Login>(LOGIN, (await cookies()).get(LOGIN)?.value);
  return flow && flow.expires > Date.now() ? flow : null;
}

export function finish(response: NextResponse, token?: string, ttl = 0) {
  response.cookies.set(LOGIN, '', options(0));
  if (token) response.cookies.set(SESSION, seal(SESSION, { token, expires: Date.now() + ttl * 1000 }), options(ttl));
}

export async function accessToken() {
  const session = unseal<Session>(SESSION, (await cookies()).get(SESSION)?.value);
  return session && session.expires > Date.now() ? session.token : null;
}

export async function clearSession() {
  (await cookies()).set(SESSION, '', options(0));
}

export function bookingPath(value: string | null) {
  if (!value || value.length > 512 || !/^\/booking(?:[/?]|$)/.test(value) || value.includes('\\')) return '/booking';
  const normalized = new URL(value, appOrigin());
  return /^\/booking(?:\/|$)/.test(normalized.pathname) ? normalized.pathname + normalized.search : '/booking';
}
