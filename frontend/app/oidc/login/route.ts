import { createHash, randomBytes } from 'node:crypto';
import { NextResponse, type NextRequest } from 'next/server';
import { appOrigin, begin, bookingPath, clientId, oidc } from '../../booking/session';

export function GET(request: NextRequest) {
  const origin = appOrigin();
  const state = randomBytes(24).toString('base64url');
  const verifier = randomBytes(32).toString('base64url');
  const next = bookingPath(request.nextUrl.searchParams.get('next'));
  const destination = new URL(next, origin);
  const provider = /^\/booking\/(provider|operations)(\/|$)/.test(destination.pathname)
    || (destination.pathname === '/booking/feedback' && destination.searchParams.get('audience') === 'provider');
  const url = new URL(oidc() + '/protocol/openid-connect/auth');
  url.search = new URLSearchParams({
    client_id: clientId, redirect_uri: `${origin}/oidc/callback`,
    response_type: 'code', scope: 'openid email', state, code_challenge_method: 'S256',
    code_challenge: createHash('sha256').update(verifier).digest('base64url'),
  }).toString();
  if (provider) {
    url.searchParams.set('acr_values', '2');
    url.searchParams.set('claims', JSON.stringify({ id_token: { acr: { essential: true, values: ['2'] } } }));
  }
  const response = NextResponse.redirect(url);
  response.headers.set('Cache-Control', 'no-store');
  try {
    begin(response, { state, verifier, next });
  } catch {
    return NextResponse.redirect(new URL('/booking?notice=configuration', origin));
  }
  return response;
}
