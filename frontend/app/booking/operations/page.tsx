import Link from 'next/link';
import { redirect } from 'next/navigation';
import { identifier, Params, value } from '../../discovery';
import { api } from '../api';
import { BookingNav, Notice, SignIn } from '../components';

const groups = {
  accounts: 'Booking accounts', facilities: 'Facilities', practitioners: 'Practitioners',
  districts: 'Districts', localities: 'Localities', catalogue: 'Catalogue versions', 'aid-plans': 'Medical aid plans',
  verification: 'Registration history', corrections: 'Corrections', plans: 'Subscription plans', flags: 'Feature flags',
  deliveries: 'Delivery review', imports: 'Import batches',
} as const;
type Group = keyof typeof groups;
type Row = { id: string; label: string; state: string; detail: string };
type Records = { writable: boolean; rows: Row[]; more: boolean };
type Summary = { role: string; metrics: Record<string, number> };
type Action = { code: string; label: string; valueLabel?: string; fixed?: string };

function actions(group: Group, row: Row): Action[] {
  switch (group) {
    case 'accounts': return row.state === 'ACTIVE' ? [{ code: 'SUSPEND_ACCOUNT', label: 'Suspend booking account' }]
      : [{ code: 'RESTORE_ACCOUNT', label: 'Restore booking account' }];
    case 'facilities': return [
      ...(row.state === 'ACTIVE' ? [{ code: 'SUSPEND_FACILITY', label: 'Suspend facility' }] : []),
      { code: 'VERIFY_FACILITY', label: 'Record registration approval', valueLabel: 'Evidence reference' },
      { code: 'REVOKE_FACILITY', label: 'Revoke registration', valueLabel: 'Evidence reference' },
    ];
    case 'practitioners': return [
      ...(row.state === 'ACTIVE' ? [{ code: 'SUSPEND_PRACTITIONER', label: 'Suspend practitioner' }] : []),
      { code: 'VERIFY_PRACTITIONER', label: 'Record registration approval', valueLabel: 'Evidence reference' },
      { code: 'REVOKE_PRACTITIONER', label: 'Revoke registration', valueLabel: 'Evidence reference' },
    ];
    case 'districts': return [{ code: 'RENAME_DISTRICT', label: 'Rename district', valueLabel: 'New name' }];
    case 'localities': return [{ code: 'RENAME_LOCALITY', label: 'Rename locality', valueLabel: 'New name' }];
    case 'aid-plans': return [{ code: 'RENAME_AID_PLAN', label: 'Rename aid plan', valueLabel: 'New name' }];
    case 'catalogue': return row.state === 'RETIRED' ? [] : [{ code: 'RETIRE_CATALOGUE', label: 'Retire catalogue version' }];
    case 'corrections': return row.state === 'PENDING' ? [
      { code: 'APPROVE_CORRECTION', label: 'Approve correction for application', valueLabel: 'Review reason' },
      { code: 'REJECT_CORRECTION', label: 'Reject correction', valueLabel: 'Review reason' },
    ] : [];
    case 'plans': return [{ code: 'SAVE_PLAN', label: 'Save plan name', valueLabel: 'New name' }];
    case 'flags': return [{ code: 'SET_FLAG', label: row.state === 'ON' ? 'Turn off flag' : 'Turn on flag', fixed: row.state === 'ON' ? 'false' : 'true' }];
    case 'deliveries': return [
      ...(row.label.startsWith('SMS') && row.state === 'REVIEW' ? [{ code: 'RETRY_SMS', label: 'Requeue with the same delivery key' }] : []),
      ...(row.detail === 'REVIEW_CLOSED' ? [] : [{ code: 'CLOSE_DELIVERY', label: 'Close delivery review' }]),
    ];
    default: return [];
  }
}

async function mutate(form: FormData) {
  'use server';
  const kind = String(form.get('kind') || '');
  const path = Object.hasOwn(groups, kind) ? `/booking/operations?kind=${kind}&` : '/booking/operations?';
  const result = await api('/api/v1/operations/command', {
    action: String(form.get('action') || ''), id: String(form.get('id') || ''), value: String(form.get('value') || ''),
  });
  const notice = ({ 204: 'updated', 400: 'input', 401: 'login', 403: 'forbidden', 409: 'conflict' } as Record<number, string>)[result.status] || 'unavailable';
  redirect(path + 'notice=' + notice);
}

export default async function Operations({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const requested = value(params, 'kind');
  const group = Object.hasOwn(groups, requested) ? requested as Group : null;
  const page = /^\d{1,4}$/.test(value(params, 'page')) ? Number(value(params, 'page')) : 0;
  const id = value(params, 'review');
  const summary = await api<Summary>('/api/v1/operations/summary');
  const records = group && summary.data ? await api<Records>(`/api/v1/operations/records/${group}?page=${page}`) : null;
  const correction = group === 'corrections' && records?.data?.writable && identifier.test(id)
    ? await api<{ proposal: string }>(`/api/v1/operations/corrections/${id}`) : null;
  return <main id="main">
    <BookingNav signedIn={summary.status !== 401} />
    <h1>Operations</h1>
    {value(params, 'notice') === 'updated' ? <p role="status">Operation recorded.</p> : <Notice notice={value(params, 'notice')} />}
    {summary.status === 401 || summary.status === 403 ? <SignIn next="/booking/operations" provider />
      : summary.data ? <>
        <nav className="actions" aria-label="Operations sections">
          <Link href="/booking/operations" aria-current={!group ? 'page' : undefined}>Summary</Link>
          <Link href="/booking/operations/pilot">Pilot release</Link>
          <Link href="/booking/operations/commercial">Commercial operations</Link>
          <Link href="/booking/operations/national">National rollout</Link>
          <Link href="/booking/operations/assurance">Continuous assurance</Link>
          {Object.entries(groups).map(([key, title]) =>
            <Link key={key} href={`?kind=${key}`} aria-current={group === key ? 'page' : undefined}>{title}</Link>)}
        </nav>
        {!group ? <section>
          <h2>Operational report</h2>
          <a href="/booking/operations/report">Download aggregate CSV</a>
          <dl className="cards">{Object.entries(summary.data.metrics).map(([name, count]) =>
            <div className="card" key={name}><dt>{name.replaceAll('_', ' ')}</dt><dd>{count}</dd></div>)}</dl>
        </section> : <section>
          <h2>{groups[group]}</h2>
          {correction?.data && <div className="card"><h3>Proposed change</h3><p className="booking-terms">{correction.data.proposal}</p></div>}
          {records?.data?.writable && group === 'plans' && <form action={mutate} className="card">
            <input type="hidden" name="kind" value={group} /><input type="hidden" name="action" value="SAVE_PLAN" />
            <label>Plan code <input name="id" pattern="[A-Z][A-Z0-9_]{0,39}" required /></label>
            <label>Plan name <input name="value" maxLength={120} required /></label><button>Create draft plan</button>
          </form>}
          {records?.data ? <>
            {!records.data.rows.length && <p>No records on this page.</p>}
            <div className="cards">{records.data.rows.map(row => <article className="card" key={row.id}>
              <h3>{row.label}</h3><p>{row.state}{row.detail && ` · ${row.detail}`}</p><p className="muted">{row.id}</p>
              {records.data?.writable && group === 'corrections' &&
                <Link href={`?kind=corrections&page=${page}&review=${row.id}`}>Read proposed change</Link>}
              {records.data?.writable && actions(group, row).map(action => <details key={action.code}>
                <summary>{action.label}</summary>
                <form action={mutate}>
                  <input type="hidden" name="kind" value={group} /><input type="hidden" name="id" value={row.id} />
                  <input type="hidden" name="action" value={action.code} />
                  {action.valueLabel ? <label>{action.valueLabel}<input name="value" maxLength={action.valueLabel === 'New name' ? 120 : 240} required /></label>
                    : <input type="hidden" name="value" value={action.fixed || ''} />}
                  <button>Apply</button>
                </form>
              </details>)}
            </article>)}</div>
            <nav className="actions" aria-label="Record pages">
              {page > 0 && <Link href={`?kind=${group}&page=${page - 1}`}>Previous page</Link>}
              {records.data.more && <Link href={`?kind=${group}&page=${page + 1}`}>Next page</Link>}
            </nav>
          </> : <Notice notice="unavailable" />}
        </section>}
      </> : <Notice notice="unavailable" />}
  </main>;
}
