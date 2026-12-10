import { type NextRequest, NextResponse } from 'next/server';
import { assurancePath } from '../../../../assurance';
import { identifier } from '../../../../discovery';
import { api } from '../../../api';

export async function GET(request: NextRequest, context: { params: Promise<{id:string}> }) {
  const { id } = await context.params;
  const dataset = request.nextUrl.searchParams.get('dataset') ?? 'account';
  const after = request.nextUrl.searchParams.get('after');
  const headers = { 'Cache-Control': 'private, no-store', 'X-Content-Type-Options': 'nosniff' };
  if (!identifier.test(id) || !['account','appointments','payments'].includes(dataset) || (after && !identifier.test(after))) {
    return new NextResponse('Invalid export reference', { status: 400, headers });
  }
  const query = new URLSearchParams({ dataset });
  if (after) query.set('after',after);
  const result = await api<unknown>(`${assurancePath}/privacy/requests/${id}/export?${query}`);
  if (!result.data) return new NextResponse('Export unavailable', { status: result.status, headers });
  return NextResponse.json(result.data, { headers: { ...headers, 'Content-Disposition': `attachment; filename="zimedis-${dataset}.json"` } });
}
