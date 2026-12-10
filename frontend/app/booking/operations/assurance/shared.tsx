import Link from 'next/link';
import { BookingNav } from '../../components';

export const consoleRoute = '/booking/operations/assurance';

const notices: Record<string,string> = {
  saved: 'Record updated.',
  rollback: 'The canary exceeded its limits. Confirm the rollback after restoring the deployment.',
  forbidden: 'This action requires an authorised staff role and MFA.',
  conflict: 'The current record state or evidence does not allow this action.',
  input: 'Check the references and values and try again.',
  unavailable: 'The action is temporarily unavailable.',
};

export function AssuranceNav({ signedIn }: { signedIn: boolean }) {
  return <>
    <BookingNav signedIn={signedIn} />
    <nav className="actions" aria-label="Continuous assurance">
      <Link href="/booking/operations">Operations</Link>
      <Link href={consoleRoute}>Assurance checks</Link>
      <Link href={`${consoleRoute}/privacy`}>Privacy cases</Link>
      <Link href={`${consoleRoute}/releases`}>Releases and incidents</Link>
      <Link href={`${consoleRoute}/reviews`}>Commercial and roadmap reviews</Link>
    </nav>
  </>;
}

export function AssuranceNotice({ notice }: { notice: string }) {
  return Object.hasOwn(notices,notice) ? <p className="card" role="status">{notices[notice]}</p> : null;
}

export function Evidence({ name = 'evidence', title = 'Evidence reference', required = true }: { name?:string; title?:string; required?:boolean }) {
  return <label>{title}<input name={name} maxLength={160} required={required} /></label>;
}
