import Link from 'next/link';
import { redirect } from 'next/navigation';
import { assurancePath } from '../../assurance';
import { discovery, identifier, type Listing, type Params, value } from '../../discovery';
import { api } from '../api';
import { BookingNav, SignIn, statusLabel } from '../components';
import { accessToken } from '../session';

const categories = ['REGISTRATION','PRICE','CONTACT','LOCATION','ACCESSIBILITY','MEDICAL_AID'];

async function submit(id: string, form: FormData) {
  'use server';
  if (!identifier.test(id)) redirect('/support');
  const result = await api(`${assurancePath}/corrections`, { offeringId: id,
    category: String(form.get('category') ?? ''), details: String(form.get('details') ?? '').trim() });
  redirect(`/booking/correction?offering=${id}&notice=${result.status < 300 ? 'saved' : 'error'}`);
}

export default async function CorrectionPage({ searchParams }: { searchParams: Promise<Params> }) {
  const query = await searchParams;
  const id = value(query,'offering');
  const [token, listing] = await Promise.all([
    accessToken(), identifier.test(id) ? discovery<Listing>(`/api/v1/service-offerings/${id}`) : null,
  ]);
  const notice = value(query,'notice');
  return <main id="main">
    <BookingNav signedIn={!!token} />
    <h1>Report a listing issue</h1>
    {notice === 'saved' && <p className="card" role="status">Your correction is awaiting review.</p>}
    {notice === 'error' && <p className="card" role="status">The correction could not be submitted. Check the listing and try again.</p>}
    {listing?.data ? <>
      <p>{listing.data.offering.serviceName} at {listing.data.offering.facilityName}</p>
      {token ? <form className="card" action={submit.bind(null,id)}>
        <label>Listing detail<select name="category">{categories.map(category =>
          <option key={category} value={category}>{statusLabel(category)}</option>)}</select></label>
        <label>What needs updating?<textarea name="details" maxLength={500} required /></label>
        <p>Describe the public listing detail and its source. Keep patient information out of this form.</p>
        <button>Submit correction</button>
      </form> : <p><SignIn next={`/booking/correction?offering=${id}`} /></p>}
      <p><Link href={`/offerings/${id}`}>Return to listing</Link></p>
    </> : <p>Open the offering you want to correct from the <Link href="/">directory</Link>.</p>}
  </main>;
}
