'use server';

import { redirect } from 'next/navigation';
import { identifier } from '../../discovery';
import { api } from '../api';

export type NavigationAnswer = { kind: string; text: string; citation?: string; url?: string };

export async function navigate(_previous: NavigationAnswer | null, form: FormData): Promise<NavigationAnswer> {
  const { data } = await api<NavigationAnswer>('/api/v1/commercial/navigation', { question: field(form, 'question') });
  return data ?? { kind: 'DIRECTORY', text: 'Use the directory to explore available services.', citation: 'ZIMEDIS directory', url: '/' };
}

function field(form: FormData, key: string) {
  const input = form.get(key);
  return typeof input === 'string' ? input.trim() : '';
}

export async function commercialCommand(surface: 'patient' | 'provider' | 'operations', command: string, form: FormData) {
  const get = (name: string) => field(form, name);
  const id = get('id');
  const tenant = get('tenant');
  const evidence = get('evidence');
  const action = get('action');
  const returnTo = surface === 'patient' ? '/booking/commercial'
    : `/booking/${surface}/commercial${identifier.test(tenant) && surface === 'provider' ? `?tenant=${tenant}` : ''}`;
  const back = (notice: string): never => redirect(`${returnTo}${returnTo.includes('?') ? '&' : '?'}notice=${notice}`);
  const withId = (stem: string, suffix = '') => identifier.test(id) ? `${stem}/${id}${suffix}` : '';
  let path = '';
  let body: unknown = {};
  if (surface === 'patient') {
    switch (command) {
      case 'checkout':
        path = '/payments';
        body = { appointmentId: get('appointment'), priceId: get('price') };
        break;
      case 'requestRefund': path = withId('/payments', '/refund'); break;
      case 'interest': path = withId('/outreach', '/interest'); break;
      case 'consent':
        path = '/referrals/consent';
        body = { appointmentId: get('appointment'), targetOfferingId: get('offering'), accepted: get('accepted') === 'on' };
        break;
      case 'withdraw': path = withId('/referrals'); body = { action: 'WITHDRAW' }; break;
      case 'review':
        path = '/reviews';
        body = { appointmentId: get('appointment'), topic: get('topic'), experience: get('experience') };
        break;
    }
  }
  if (surface === 'provider') {
    switch (command) {
      case 'invoice': {
        const [planCode, version] = get('plan').split(':');
        path = withId('/subscriptions', '/invoice');
        body = { planCode, planVersion: Number(version) };
        break;
      }
      case 'cancel': path = withId('/subscriptions', '/cancel'); break;
      case 'outreach':
        path = '/outreach';
        body = { offeringId: get('offering'), startsAt: harare(get('time')), capacity: Number(get('capacity')) };
        break;
      case 'refer': path = withId('/referrals'); body = { action }; break;
      case 'dispute': path = withId('/reviews', '/dispute'); body = { evidence }; break;
    }
  }
  if (surface === 'operations') {
    switch (command) {
      case 'release':
        if (['SUBSCRIPTIONS','PAYMENTS','NAVIGATION','OUTREACH','EXTERNAL_SCHEDULE','REVIEWS'].includes(id)) {
          path = `/operations/releases/${id}`;
          body = { enabled: action === 'OPEN', agreementEvidence: get('agreement'), privacyEvidence: get('privacy'),
            acceptanceEvidence: get('acceptance'), operationsEvidence: get('operations'), decisionReference: evidence };
        }
        break;
      case 'plan':
        if (/^[A-Z][A-Z0-9_]{0,39}$/.test(id)) {
          path = `/operations/plans/${id}`;
          body = { amount: get('amount'), currency: get('currency'), evidence };
        }
        break;
      case 'settle':
        path = withId('/operations/invoices', '/settle');
        body = { amount: get('amount'), currency: get('currency'), reference: evidence };
        break;
      case 'refund': path = withId('/operations/payments', '/refund'); body = { evidence }; break;
      case 'outreach': path = withId('/operations/outreach'); body = { action, evidence }; break;
      case 'review': path = withId('/operations/reviews'); body = { action, evidence }; break;
      case 'external':
        path = '/operations/external';
        body = { offeringId: get('offering'), bookingUrl: get('url'), evidence };
        break;
      case 'externalRevoke': path = withId('/operations/external', '/revoke'); break;
      case 'source':
        path = '/operations/navigation';
        body = { sourceId: get('source'), topic: get('topic'), title: get('title'), text: get('text'), url: get('url'),
          expiresAt: harare(get('time')) };
        break;
      case 'sourceRevoke': path = withId('/operations/navigation', '/revoke'); break;
    }
  }
  if (!path) back('input');
  const result = await api<{ checkoutUrl?: string }>(`/api/v1/commercial${path}`, body);
  if (surface === 'patient' && command === 'checkout' && result.data?.checkoutUrl?.startsWith('https://')) {
    redirect(result.data.checkoutUrl);
  }
  if (result.status >= 200 && result.status < 300) back('saved');
  back(({ 400: 'input', 401: 'login', 403: 'forbidden', 404: 'missing', 409: 'conflict' } as Record<number, string>)[result.status] ?? 'unavailable');
}

function harare(value: string) {
  return /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(value) ? `${value}:00+02:00` : null;
}
