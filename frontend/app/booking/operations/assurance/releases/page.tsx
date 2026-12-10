import { assurancePath } from '../../../../assurance';
import { type Params, value } from '../../../../discovery';
import { api, timeLabel } from '../../../api';
import { SignIn, statusLabel } from '../../../components';
import { assuranceCommand } from '../actions';
import { AssuranceNav, AssuranceNotice, Evidence, consoleRoute } from '../shared';

type Release = { id: string; version: string; state: string; artifact: string; scope: string; readiness_reference: string;
  rollback_reference: string; flag_code: string | null; minimum_requests: number; max_p95_ms: number; max_error_bps: number;
  requests: number | null; errors: number | null; p95_ms: number | null; canary_percent: number | null; assessment_reference: string | null };
type Incident = { id: string; service: string; severity: string; state: string; owner: string; public_title: string | null;
  public_update: string | null; updated_at: string; reference: string; review_due: string | null; review_reference: string | null };
const operations = `${assurancePath}/operations`;
const services = ['DIRECTORY','BOOKING','MESSAGING','PAYMENTS','IDENTITY','OTHER'];

export default async function ReleasesPage({ searchParams }: { searchParams: Promise<Params> }) {
  const [releases, incidents, staff] = await Promise.all([
    api<Release[]>(`${operations}/releases`), api<Incident[]>(`${operations}/incidents`), api<{role:string}>(`${operations}/queue`),
  ]);
  const writable = staff.data?.role === 'OPERATOR';
  return <main id="main">
    <AssuranceNav signedIn={releases.status !== 401} />
    <h1>Releases and incidents</h1>
    <AssuranceNotice notice={value(await searchParams,'notice')} />
    {releases.status === 401 || releases.status === 403 ? <p><SignIn next={`${consoleRoute}/releases`} provider /></p>
      : !releases.data && <p>Release records are unavailable.</p>}
    {releases.data && <section><h2>Release decisions</h2>
      {writable && <details className="card"><summary>Prepare a release</summary>
        <form action={assuranceCommand.bind(null,'release','')}>
          <Evidence name="version" title="Release version" /><Evidence name="artifact" title="Immutable artifact reference" />
          <label>Deployment scope<input name="scope" maxLength={240} required /></label>
          <Evidence name="readiness" title="Readiness and approval evidence" /><Evidence name="rollback" title="Rollback plan reference" />
          <label>Feature flag to disable on failure<select name="flag"><option value="">No linked flag</option>
            <option value="LIVE_BOOKING">Live booking</option><option value="NOTIFICATION_DELIVERY">Notification delivery</option></select></label>
          <Count name="minimum" label="Minimum observed requests" min={1} />
          <Count name="maxP95" label="Maximum p95 (milliseconds)" min={1} />
          <Count name="maxErrors" label="Maximum errors (basis points)" min={0} max={10000} />
          <button>Record release draft</button>
        </form>
      </details>}
      {!releases.data.length && <p>No release records.</p>}
      {releases.data.map(release => <article className="card" key={release.id}>
        <h3>{release.version} · {statusLabel(release.state)}</h3>
        <p>{release.scope} · Artifact {release.artifact}</p>
        <p>Readiness {release.readiness_reference} · Rollback {release.rollback_reference}</p>
        <p>Minimum {release.minimum_requests} requests · p95 at most {release.max_p95_ms} ms · errors at most {release.max_error_bps} basis points</p>
        {release.flag_code && <p>Linked flag {statusLabel(release.flag_code)}</p>}
        {release.canary_percent && <p>Canary {release.canary_percent}%</p>}
        {release.requests !== null && <p>Observed {release.requests} requests, {release.errors} errors, p95 {release.p95_ms} ms</p>}
        {release.assessment_reference && <p>Assessment or rollback evidence {release.assessment_reference}</p>}
        {writable && release.state === 'DRAFT' && <form action={assuranceCommand.bind(null,'releaseDecision',release.id)}>
          <Count name="percent" label="Canary traffic percent" min={1} max={25} />
          <Evidence title="Canary deployment and approval reference" />
          <button name="action" value="CANARY">Record active canary</button>
        </form>}
        {writable && release.state === 'CANARY' && <form action={assuranceCommand.bind(null,'releaseDecision',release.id)}>
          <Count name="requests" label="Observed requests" min={1} /><Count name="errors" label="Observed errors" min={0} />
          <Count name="p95" label="Observed p95 (milliseconds)" min={1} />
          <Evidence title="Canary measurement and promotion evidence" />
          <label>Public release note for a passing canary<textarea name="releaseNote" maxLength={500} /></label>
          <button name="action" value="ASSESS">Record rollout decision</button>
        </form>}
        {writable && ['CANARY','PROMOTED','ROLLBACK_REQUIRED'].includes(release.state) &&
          <form action={assuranceCommand.bind(null,'releaseDecision',release.id)}>
            <Evidence title="Completed deployment rollback reference" />
            <button name="action" value="ROLLBACK" className="secondary">Record rollback</button>
          </form>}
      </article>)}
    </section>}
    {incidents.data && <section><h2>Incident response</h2>
      {writable && <details className="card"><summary>Open an incident</summary>
        <form action={assuranceCommand.bind(null,'incident','')}>
          <label>Affected service<select name="service">{services.map(service => <option key={service} value={service}>{statusLabel(service)}</option>)}</select></label>
          <label>Severity<select name="severity"><option>MINOR</option><option>MAJOR</option><option>CRITICAL</option></select></label>
          <label>Incident owner<input name="owner" maxLength={120} required /></label>
          <Evidence title="Incident evidence reference" /><button>Open incident</button>
        </form>
      </details>}
      {!incidents.data.length && <p>No incident records.</p>}
      {incidents.data.map(incident => <article className="card" key={incident.id}>
        <h3>{statusLabel(incident.service)} · {statusLabel(incident.state)}</h3>
        <p>{incident.owner} · {statusLabel(incident.severity)} · {timeLabel(incident.updated_at)}</p>
        <p>Incident reference {incident.reference}</p>
        {incident.review_due && <p>Post-incident review due {incident.review_due}</p>}
        {incident.review_reference && <p>Review and corrective-work evidence {incident.review_reference}</p>}
        {writable && incident.state !== 'REVIEWED' && <form action={assuranceCommand.bind(null,'incidentUpdate',incident.id)}>
          <label>Incident state<select name="state" defaultValue={incident.state}>
            {(incident.state === 'RESOLVED' ? ['RESOLVED','REVIEWED'] : ['INVESTIGATING','MONITORING','RESOLVED']).map(state =>
              <option value={state} key={state}>{statusLabel(state)}</option>)}
          </select></label>
          <label>Public bulletin<select name="bulletin"><option value="">Keep current bulletin</option>
            <option value="PUBLISH">Publish updated bulletin</option><option value="WITHDRAW">Withdraw bulletin</option></select></label>
          <label>Public title<input name="title" defaultValue={incident.public_title ?? ''} maxLength={120} /></label>
          <label>Public update<textarea name="message" defaultValue={incident.public_update ?? ''} maxLength={500} /></label>
          <label>Post-incident review due date (when resolving)<input name="due" type="date" /></label>
          <Evidence title="Update, resolution or review evidence" /><button>Save incident update</button>
        </form>}
      </article>)}
    </section>}
  </main>;
}

function Count({name,label,min,max}:{name:string;label:string;min:number;max?:number}) {
  return <label>{label}<input type="number" name={name} min={min} max={max} required /></label>;
}
