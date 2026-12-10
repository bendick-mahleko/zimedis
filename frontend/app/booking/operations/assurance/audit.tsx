'use client';

import { useActionState } from 'react';
import { auditSearch } from './actions';

export function AuditSearch() {
  const [result, search, pending] = useActionState(auditSearch,null);
  return <section><h2>Audit access</h2>
    <form className="card" action={search}>
      <label>From (Zimbabwe date)<input type="date" name="from" defaultValue={result?.from} required /></label>
      <label>Through (Zimbabwe date)<input type="date" name="to" defaultValue={result?.to} required /></label>
      <label>Investigation reference<input name="caseReference" defaultValue={result?.caseReference} maxLength={160} required /></label>
      <div className="actions"><button name="action" value="search" disabled={pending}>Read audit events</button>
        {result?.rows.length === 100 && <button name="action" value="next" disabled={pending}>Next page</button>}</div>
    </form>
    {result && result.status !== 200 && <p role="status">Audit events are unavailable for this request.</p>}
    {result?.status === 200 && !result.rows.length && <p>No events in this window.</p>}
    {!!result?.rows.length && <ul>{result.rows.map(row => <li key={row.id}>
      {new Date(row.occurred_at).toLocaleString('en-ZW',{ timeZone:'Africa/Harare' })} CAT · {row.action} · {row.resource_type}{' '}
      {row.resource_reference} · {row.actor_reference}
    </li>)}</ul>}
  </section>;
}
