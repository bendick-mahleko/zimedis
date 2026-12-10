import Link from 'next/link';
import { redirect } from 'next/navigation';
import { Params, value } from '../../discovery';
import { pilotStatus } from '../../pilot-status';
import { api } from '../api';
import { BookingNav, Notice, SignIn } from '../components';
import { accessToken } from '../session';

const topics = [
  ['ONBOARDING', 'Getting started'], ['SEARCH', 'Finding a service'], ['DATA_ACCURACY', 'Listing accuracy and completeness'],
  ['BOOKING', 'Appointment requests'], ['ACCESSIBILITY', 'Accessibility'], ['CONNECTIVITY', 'Slow or unreliable connection'], ['SUPPORT', 'Support'],
];

async function feedback(data: FormData) {
  'use server';
  const provider = data.get('audience') === 'PROVIDER';
  const result = await api('/api/v1/pilot/learning/feedback', {
    audience: provider ? 'PROVIDER' : 'PATIENT',
    topic: String(data.get('topic') || ''), experience: String(data.get('experience') || ''),
  });
  const notice = ({ 204: 'updated', 400: 'input', 401: 'login', 403: 'forbidden', 409: 'closed' } as Record<number, string>)[result.status] || 'unavailable';
  redirect(`/booking/feedback?${provider ? 'audience=provider&' : ''}notice=${notice}`);
}

export default async function Feedback({ searchParams }: { searchParams: Promise<Params> }) {
  const params = await searchParams;
  const provider = value(params, 'audience') === 'provider';
  const notice = value(params, 'notice');
  const [pilot, token] = await Promise.all([pilotStatus(), accessToken()]);
  const open = pilot?.phase === 'OPEN' || pilot?.phase === 'PREVIEW';
  return <main id="main">
    <BookingNav signedIn={Boolean(token)} />
    <h1>{provider ? 'Provider pilot feedback' : 'Patient pilot feedback'}</h1>
    {notice === 'updated' ? <p role="status">Feedback recorded for today.</p>
      : notice === 'forbidden' ? <p role="status">{provider ? 'Sign in with MFA and an approved facility membership.'
        : 'Create a booking account and record booking consent before giving feedback.'}</p>
      : notice === 'closed' ? <p role="status">Pilot feedback is closed.</p> : <Notice notice={notice} />}
    {!open ? <p>Pilot feedback is currently closed. <Link href="/status">Check service status</Link>.</p>
      : !token || notice === 'login' || (provider && notice === 'forbidden')
        ? <SignIn next={provider ? '/booking/feedback?audience=provider' : '/booking/feedback'} provider={provider} />
        : <form action={feedback} className="card">
          <p>Tell us how the ZIMEDIS service worked for you. The pilot team reviews feedback in aggregate.</p>
          <input type="hidden" name="audience" value={provider ? 'PROVIDER' : 'PATIENT'} />
          <div className="grid">
            <label>What did you use? <select name="topic" required><option value="">Choose a topic</option>
              {topics.map(([id, title]) => <option value={id} key={id}>{title}</option>)}</select></label>
            <label>How was your experience? <select name="experience" required>
              <option value="">Choose an experience</option><option value="EASY">Easy</option>
              <option value="MIXED">Mixed</option><option value="DIFFICULT">Difficult</option>
            </select></label>
          </div>
          <p>Submitting again for the same topic updates today’s response.</p>
          <button>Send feedback</button>
        </form>}
  </main>;
}
