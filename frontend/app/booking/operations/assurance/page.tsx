import Link from 'next/link';
import { assurancePath } from '../../../assurance';
import { identifier, type Params, value } from '../../../discovery';
import { api } from '../../api';
import { SignIn, statusLabel } from '../../components';
import { assuranceCommand } from './actions';
import { AuditSearch } from './audit';
import { AssuranceNav, AssuranceNotice, consoleRoute, Evidence } from './shared';

type Control = { code: string; title: string; cadence_days: number; next_due: string; owner: string | null };
type Run = { id: string; title: string; status: string; due_on: string; owner: string | null;
  action_owner: string | null; action_due: string | null; result_reference: string | null; resolution_reference: string | null };
type Queue = { role: string; controls: Control[]; runs: Run[] };
type Flagged = { check_name: string; flagged_records: number };
type Contact = { offering_id: string; facility_name: string; service_name: string; public_contact: string | null };
const path = `${assurancePath}/operations`;

export default async function AssurancePage({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const after = value(params,'contactsAfter');
  const [queue, freshness, contacts] = await Promise.all([
    api<Queue>(`${path}/queue`), api<Flagged[]>(`${path}/freshness`),
    api<Contact[]>(`${path}/contacts${identifier.test(after) ? `?after=${after}` : ''}`),
  ]);
  const writable = queue.data?.role === 'OPERATOR';
  return <main id="main">
    <AssuranceNav signedIn={queue.status !== 401} />
    <h1>Continuous assurance</h1>
    <AssuranceNotice notice={value(params,'notice')} />
    {queue.status === 401 || queue.status === 403 ? <p><SignIn next={consoleRoute} provider /></p>
      : !queue.data && <p>The assurance queue is unavailable.</p>}
    {queue.data && <>
      <section><h2>Recurring checks</h2>
        {writable && <form action={assuranceCommand.bind(null,'refresh','')}><button>Refresh due checks</button></form>}
        <div className="cards">{queue.data.controls.map(control => <article className="card" key={control.code}>
          <h3>{control.title}</h3>
          <p>Every {control.cadence_days} days · Next due {control.next_due} · {control.owner ?? 'Owner unassigned'}</p>
          {writable && <form action={assuranceCommand.bind(null,'owner',control.code)}>
            <label>Check owner<input name="owner" defaultValue={control.owner ?? ''} maxLength={120} required /></label>
            <button>Assign owner</button>
          </form>}
        </article>)}</div>
      </section>
      <section><h2>Findings and corrective work</h2>
        {!queue.data.runs.length && <p>No checks have been queued.</p>}
        {queue.data.runs.map(run => <article className="card" key={run.id}>
          <h3>{run.title}</h3>
          <p>{statusLabel(run.status)} · Due {run.due_on} · {run.owner ?? 'Owner unassigned'}</p>
          {run.result_reference && <p>Result evidence {run.result_reference}</p>}
          {run.resolution_reference && <p>Verification evidence {run.resolution_reference}</p>}
          {run.action_owner && <p>Corrective work assigned to {run.action_owner}, due {run.action_due}</p>}
          {writable && run.status === 'DUE' && <form action={assuranceCommand.bind(null,'run',run.id)}>
            <Evidence />
            <label>Corrective owner if the check fails<input name="owner" maxLength={120} /></label>
            <label>Corrective deadline if the check fails<input type="date" name="due" /></label>
            <div className="actions"><button name="action" value="PASS">Record pass</button>
              <button name="action" value="FAIL" className="secondary">Record failure</button></div>
          </form>}
          {writable && run.status === 'ACTION_REQUIRED' && <form action={assuranceCommand.bind(null,'run',run.id)}>
            <Evidence title="Independent verification evidence" />
            <button name="action" value="VERIFY">Verify corrective work</button>
          </form>}
        </article>)}
      </section>
      {freshness.data && <section><h2>Directory follow-up</h2>
        <ul>{freshness.data.map(row => <li key={row.check_name}>{statusLabel(row.check_name)} · {row.flagged_records} flagged</li>)}</ul>
        <p><Link href="/booking/operations?kind=corrections">Review listing corrections</Link></p>
        <p><Link href="/booking/operations/commercial">Review upcoming outreach</Link></p>
        {contacts.data && <details className="card" open={identifier.test(after) ? true : undefined}>
          <summary>Contacts due for review</summary>
          {!contacts.data.length && <p>No contacts on this page.</p>}
          {contacts.data.map(contact => <article className="card" key={contact.offering_id}>
            <h3>{contact.service_name} at {contact.facility_name}</h3>
            <p>{contact.public_contact || 'Public contact missing'}</p>
            {writable && contact.public_contact && <form action={assuranceCommand.bind(null,'contact',contact.offering_id)}>
              <Evidence title="Confirmed contact evidence" /><button>Record verification</button>
            </form>}
          </article>)}
          <nav className="actions" aria-label="Contact review pages">
            {identifier.test(after) && <Link href={consoleRoute}>First page</Link>}
            {contacts.data.length === 50 && <Link href={`?contactsAfter=${contacts.data.at(-1)?.offering_id}`}>Next page</Link>}
          </nav>
        </details>}
      </section>}
      {queue.data.role === 'AUDITOR' && <AuditSearch />}
    </>}
  </main>;
}
