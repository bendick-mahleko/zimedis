'use client';

import { useActionState } from 'react';
import { navigate } from './actions';

export function NavigationHelp() {
  const [answer, action, pending] = useActionState(navigate, null);
  return <section className="card">
    <h2>Directory help</h2>
    <form action={action}>
      <label>Ask about finding services, prices or booking
        <input name="question" maxLength={300} placeholder="How do I compare prices?" required />
      </label>
      <p>Keep personal information and symptoms out of your question.</p>
      <button disabled={pending}>{pending ? 'Finding help…' : 'Find help'}</button>
    </form>
    {answer && <p role="status">{answer.text} {answer.url && ['/', '/booking', '/status'].includes(answer.url) &&
      <a href={answer.url}>{answer.citation}</a>}</p>}
  </section>;
}
