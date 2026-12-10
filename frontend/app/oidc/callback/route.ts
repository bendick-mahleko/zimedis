import { NextResponse, type NextRequest } from 'next/server';
import { appOrigin, clientId, finish, loginState, oidc } from '../../booking/session';

export async function GET(request: NextRequest) {
  const origin = appOrigin();
  const flow = await loginState();
  const code = request.nextUrl.searchParams.get('code');
  let token: string | undefined;
  let ttl = 0;
  if (flow && code && request.nextUrl.searchParams.get('state') === flow.state
      && !request.nextUrl.searchParams.has('error')) {
    try {
      const response = await fetch(oidc(true) + '/protocol/openid-connect/token', {
        method: 'POST', cache: 'no-store', signal: AbortSignal.timeout(6000),
        body: new URLSearchParams({
          grant_type: 'authorization_code', client_id: clientId, redirect_uri: `${origin}/oidc/callback`,
          code_verifier: flow.verifier, code,
        }),
      });
      if (response.ok) {
        const { access_token, expires_in, token_type } = await response.json();
        if (typeof access_token === 'string' && access_token.length < 2750
            && typeof expires_in === 'number' && expires_in > 0 && token_type?.toLowerCase() === 'bearer') {
          token = access_token;
          ttl = Math.min(300, Math.floor(expires_in));
        }
      }
    } catch {
      // The callback leaves the login flow retryable without exposing identity-server details.
    }
  }
  const response = NextResponse.redirect(new URL(token && flow ? flow.next : '/booking?notice=login', origin));
  response.headers.set('Cache-Control', 'no-store');
  finish(response, token, ttl);
  return response;
}
