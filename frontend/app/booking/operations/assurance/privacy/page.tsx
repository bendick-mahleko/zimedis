import Link from 'next/link';
import { assurancePath } from '../../../../assurance';
import { identifier, type Params, value } from '../../../../discovery';
import { api } from '../../../api';
import { SignIn, statusLabel } from '../../../components';
import { assuranceCommand } from '../actions';
import { AssuranceNav, AssuranceNotice, Evidence, consoleRoute } from '../shared';

type Case = { id: string; kind: string; state: string; due_on: string; assigned_to: string | null };
type Detail = Case & { details: string | null; account_id: string | null; decision_reference: string | null; decision_message: string | null };
const path = `${assurancePath}/operations/privacy`;

export default async function PrivacyOperations({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const selected = value(params,'case');
  const [queue, item] = await Promise.all([api<Case[]>(path), identifier.test(selected) ? api<Detail>(`${path}/${selected}`) : null]);
  const detail = item?.data;
  return <main id="main">
    <AssuranceNav signedIn={queue.status !== 401} />
    <h1>Privacy cases</h1>
    <AssuranceNotice notice={value(params,'notice')} />
    {queue.status === 401 || queue.status === 403 ? <p><SignIn next={`${consoleRoute}/privacy`} provider /></p>
      : !queue.data && <p>The privacy queue is unavailable.</p>}
    {queue.data && <>
      {queue.data.length ? <ul>{queue.data.map(row => <li key={row.id}><Link href={`?case=${row.id}`} prefetch={false}
        aria-current={row.id === detail?.id ? 'page' : undefined}>
        {statusLabel(row.kind)} · {statusLabel(row.state)} · Due {row.due_on} · {row.id}
      </Link></li>)}</ul> : <p>No privacy cases recorded.</p>}
      {detail && <section className="card">
        <h2>{statusLabel(detail.kind)} case</h2>
        <p>{statusLabel(detail.state)} · Due {detail.due_on} · {detail.assigned_to ?? 'Unassigned'}</p>
        {detail.account_id && <p>Booking account reference {detail.account_id}</p>}
        {detail.details && <p>{detail.details}</p>}
        {detail.decision_reference && <p>Decision evidence {detail.decision_reference}</p>}
        {detail.decision_message && <p>{detail.decision_message}</p>}
        {detail.state === 'SUBMITTED' && <form action={assuranceCommand.bind(null,'privacy',detail.id)}>
          <button name="action" value="REVIEW">Assign to me for review</button>
        </form>}
        {detail.state === 'IN_REVIEW' && <form action={assuranceCommand.bind(null,'privacy',detail.id)}>
          <Evidence title="Decision or fulfilment evidence" />
          <label>Response to the requester<textarea name="message" maxLength={500} required /></label>
          <div className="actions"><button name="action" value="COMPLETE">Complete request</button>
            <button name="action" value="DECLINE" className="secondary">Decline request</button></div>
        </form>}
      </section>}
    </>}
  </main>;
}
