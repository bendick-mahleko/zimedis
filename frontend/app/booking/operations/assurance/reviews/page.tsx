import { assurancePath } from '../../../../assurance';
import { type Params, value } from '../../../../discovery';
import { api } from '../../../api';
import { SignIn, statusLabel } from '../../../components';
import { assuranceCommand } from '../actions';
import { AssuranceNav, AssuranceNotice, Evidence, consoleRoute } from '../shared';

type Actual = { currency: string; paid_invoices: number; subscription_settlements: number; settled_payments: number;
  gross_payments: number; refunded_payments: number; refunds: number };
type Review = { id: string; startOn: string; endOn: string; ledgerReference: string; findingReference: string; metrics: Actual[] };
type Roadmap = { id: string; topic: string; state: string; discovery_reference: string; risk_reference: string; decision_reference: string | null };
const operations = `${assurancePath}/operations`;
const topics = ['TELEMEDICINE','EHR','PRESCRIPTIONS','CLAIMS','PHARMACY','TRANSPORT','USSD','VOICE','SADC'];

export default async function ReviewPage({ searchParams }:{searchParams:Promise<Params>}) {
  const params = await searchParams;
  const from = value(params,'from');
  const to = value(params,'to');
  const valid = [from,to].every(day => /^\d{4}-\d{2}-\d{2}$/.test(day));
  const [finance, roadmap, staff, preview] = await Promise.all([
    api<Review[]>(`${operations}/commercial-reviews`), api<Roadmap[]>(`${operations}/roadmap`), api<{role:string}>(`${operations}/queue`),
    valid ? api<Actual[]>(`${operations}/commercial-preview?from=${from}&to=${to}`) : null,
  ]);
  const writable = staff.data?.role === 'OPERATOR';
  return <main id="main">
    <AssuranceNav signedIn={roadmap.status !== 401} />
    <h1>Commercial and roadmap reviews</h1>
    <AssuranceNotice notice={value(params,'notice')} />
    {roadmap.status === 401 || roadmap.status === 403 ? <p><SignIn next={`${consoleRoute}/reviews`} provider /></p> : null}
    {finance.data && <section><h2>Commercial reconciliation</h2>
      <form className="card" method="get">
        <label>First completed day<input name="from" type="date" defaultValue={from} required /></label>
        <label>Last completed day<input name="to" type="date" defaultValue={to} required /></label>
        <button>Preview ledger totals</button>
      </form>
      {preview?.status === 400 && <p role="status">Choose up to 92 completed Zimbabwe calendar days.</p>}
      {preview?.data && <article className="card"><h3>Ledger totals for {from} through {to}</h3>
        <Totals rows={preview.data} />
        <form action={assuranceCommand.bind(null,'commercial','')}>
          <input type="hidden" name="from" value={from} /><input type="hidden" name="to" value={to} />
          <Evidence name="ledger" title="Reconciled ledger reference" /><Evidence name="finding" title="Review findings reference" />
          <button>Record reconciled review</button>
        </form>
      </article>}
      {finance.data.map(review => <article className="card" key={review.id}>
        <h3>{review.startOn} through {review.endOn}</h3>
        <p>Ledger {review.ledgerReference} · Findings {review.findingReference}</p>
        <Totals rows={review.metrics} />
      </article>)}
    </section>}
    {roadmap.data && <section><h2>Later roadmap proposals</h2>
      {writable && <form className="card" action={assuranceCommand.bind(null,'roadmap','')}>
        <label>Topic<select name="topic">{topics.map(topic => <option key={topic} value={topic}>{statusLabel(topic)}</option>)}</select></label>
        <Evidence name="discovery" title="Discovery evidence" /><Evidence name="risk" title="Risk review evidence" />
        <button>Propose for review</button>
      </form>}
      {!roadmap.data.length && <p>No roadmap proposals.</p>}
      {roadmap.data.map(item => <article className="card" key={item.id}>
        <h3>{statusLabel(item.topic)} · {statusLabel(item.state)}</h3>
        <p>Discovery {item.discovery_reference} · Risk {item.risk_reference}</p>
        {item.decision_reference && <p>Decision {item.decision_reference}</p>}
        {writable && item.state === 'PROPOSED' && <form action={assuranceCommand.bind(null,'roadmapDecision',item.id)}>
          <Evidence title="Independent roadmap decision reference" />
          <div className="actions"><button name="action" value="PLAN">Approve planning</button>
            <button name="action" value="DEFERRED" className="secondary">Defer</button></div>
        </form>}
      </article>)}
    </section>}
  </main>;
}

function Totals({rows}:{rows:Actual[]}) {
  return <ul>{rows.map(row => <li key={row.currency}><strong>{row.currency}</strong> · {row.paid_invoices} paid invoices
    ({row.subscription_settlements}) · {row.settled_payments} settled payments ({row.gross_payments}) · {row.refunded_payments} refunds ({row.refunds})
  </li>)}</ul>;
}
