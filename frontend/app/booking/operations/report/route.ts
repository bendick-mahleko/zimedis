import { accessToken } from '../../session';

export async function GET() {
  const token = await accessToken();
  if (!token) return new Response('Sign in to operations', { status: 401 });
  try {
    const result = await fetch(new URL('/api/v1/operations/report.csv', process.env.ZIMEDIS_API_URL || 'http://127.0.0.1:8080'), {
      headers: { Authorization: `Bearer ${token}` }, cache: 'no-store', signal: AbortSignal.timeout(6000),
    });
    if (!result.ok) return new Response('Report unavailable', { status: result.status });
    return new Response(result.body, { headers: {
      'Cache-Control': 'no-store', 'Content-Type': 'text/csv; charset=utf-8',
      'Content-Disposition': 'attachment; filename=zimedis-operations.csv',
    } });
  } catch {
    return new Response('Report unavailable', { status: 503 });
  }
}
