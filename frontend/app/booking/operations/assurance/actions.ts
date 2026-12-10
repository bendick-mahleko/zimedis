'use server';

import { redirect } from 'next/navigation';
import { assurancePath } from '../../../assurance';
import { identifier } from '../../../discovery';
import { api } from '../../api';

const route = '/booking/operations/assurance';
const base = `${assurancePath}/operations`;

export async function assuranceCommand(command: string,id: string,form: FormData) {
  const field = (name: string) => String(form.get(name) ?? '').trim();
  const optional = (name: string) => field(name) || null;
  const metric = (name: string) => field(name) ? Number(field(name)) : null;
  const action = field('action');
  const evidence = field('evidence');
  let endpoint = '';
  let destination = route;
  let body: unknown = {};
  switch (command) {
    case 'refresh': endpoint = '/queue/refresh'; break;
    case 'owner':
      if (/^[A-Z_]{1,30}$/.test(id)) endpoint = `/controls/${id}/owner`;
      body = { owner: field('owner') }; break;
    case 'run':
      if (identifier.test(id)) endpoint = `/runs/${id}`;
      body = { action, evidence, actionOwner: optional('owner'), actionDue: optional('due') }; break;
    case 'contact':
      if (identifier.test(id)) endpoint = `/contacts/${id}/verify`;
      body = { evidence }; break;
    case 'privacy':
      if (identifier.test(id)) {
        endpoint = `/privacy/${id}`;
        destination += `/privacy?case=${id}`;
      }
      body = { action, evidence, message: optional('message') }; break;
    case 'release':
      destination += '/releases';
      endpoint = '/releases';
      body = { version: field('version'), artifact: field('artifact'), scope: field('scope'),
        readinessReference: field('readiness'), rollbackReference: field('rollback'), flagCode: optional('flag'),
        minimumRequests: metric('minimum'), maxErrorBps: metric('maxErrors'), maxP95Ms: metric('maxP95') };
      break;
    case 'releaseDecision':
      destination += '/releases';
      if (identifier.test(id)) endpoint = `/releases/${id}`;
      body = { action, evidence, percent: metric('percent'), requests: metric('requests'), errors: metric('errors'),
        p95Ms: metric('p95'), releaseNote: optional('releaseNote') };
      break;
    case 'incident':
      destination += '/releases';
      endpoint = '/incidents';
      body = { service: field('service'), severity: field('severity'), owner: field('owner'), evidence };
      break;
    case 'incidentUpdate':
      destination += '/releases';
      if (identifier.test(id)) endpoint = `/incidents/${id}`;
      body = { state: field('state'), evidence, reviewDue: optional('due'), title: optional('title'), message: optional('message'),
        publish: ({ PUBLISH: true, WITHDRAW: false } as Record<string,boolean>)[field('bulletin')] ?? null };
      break;
    case 'commercial':
      destination += '/reviews';
      endpoint = '/commercial-reviews';
      body = { from: field('from'), to: field('to'), ledgerReference: field('ledger'), findingReference: field('finding') };
      break;
    case 'roadmap':
      destination += '/reviews';
      endpoint = '/roadmap';
      body = { topic: field('topic'), discoveryReference: field('discovery'), riskReference: field('risk') };
      break;
    case 'roadmapDecision':
      destination += '/reviews';
      if (identifier.test(id)) endpoint = `/roadmap/${id}`;
      body = { state: action, evidence };
      break;
  }
  const result = endpoint ? await api<{state?:string}>(`${base}${endpoint}`,body) : { status: 400 };
  const notice = result.data?.state === 'ROLLBACK_REQUIRED' ? 'rollback' : result.status < 300 ? 'saved'
    : result.status === 401 || result.status === 403 ? 'forbidden' : result.status === 409 ? 'conflict'
      : result.status >= 500 ? 'unavailable' : 'input';
  redirect(`${destination}${destination.includes('?') ? '&' : '?'}notice=${notice}`);
}

export type AuditRow = { id: string; occurred_at: string; action: string; resource_type: string; resource_reference: string; actor_reference: string };
export type AuditResult = { status: number; rows: AuditRow[]; from: string; to: string; caseReference: string };

export async function auditSearch(previous: AuditResult | null, form: FormData): Promise<AuditResult> {
  const from = String(form.get('from') ?? '');
  const to = String(form.get('to') ?? '');
  const caseReference = String(form.get('caseReference') ?? '').trim();
  const useCursor = form.get('action') === 'next' && previous?.from === from && previous.to === to
    && previous.caseReference === caseReference;
  const before = useCursor ? previous.rows.at(-1)?.id : null;
  const result = await api<AuditRow[]>(`${base}/audit/search`,{ from, to, caseReference, before });
  return { status: result.status, rows: result.data ?? [], from, to, caseReference };
}
