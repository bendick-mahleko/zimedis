export type Params = Record<string, string | string[] | undefined>;

export type Listing = {
  offering: {
    id: string; serviceId: string; facilityId: string; practitionerId: string | null;
    facilityName: string; practitionerName: string | null; serviceName: string;
    specialties: string[]; province: string; districts: string[]; locality: string;
    address: string | null; publicContact: string | null; ownership: string;
    languages: string[]; ageGroups: string[]; accessibility: string[]; modality: string | null;
    referralRequired: boolean | null; outreach: boolean | null; bookingMode: string;
    latitude: number | null; longitude: number | null; distanceKm: number | null;
    registrationCheckedAt: string | null; publishedAt: string; sourceName: string;
  };
  registrationFreshness: string;
  prices: Price[];
  aid: Aid[];
};

export type Price = {
  price: { amount: number; currency: string; feeType: string; priceKind: string; validFrom: string;
    verifiedAt: string; sourceName: string };
  freshness: string;
};

export type Aid = {
  aid: { planId: string; planName: string; societyName: string; acceptance: string;
    directBilling: boolean | null; verifiedAt: string; sourceName: string };
  freshness: string;
};

export type SearchPage = { results: Listing[]; next: string | null; retrievedAt: string; journey?: string | null };
export type Comparison = {
  policyVersion: string;
  priceUpperBound: number | null;
  results: { listing: Listing; comparisonPrice: Price | null; selectedAid: Aid[];
    score: { total: number; known: number; components: { label: string; points: number; weight: number; known: boolean }[] } }[];
};

export const identifier = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function value(params: Params, key: string) {
  const found = params[key];
  return (Array.isArray(found) ? found[0] : found)?.trim() ?? '';
}

export function date(value: string) {
  return new Intl.DateTimeFormat('en-ZW', { dateStyle: 'medium', timeZone: 'Africa/Harare' }).format(new Date(value));
}

export function bookingMode(mode: string) {
  return ({ CONTACT_ONLY: 'Contact the provider', REQUEST: 'Appointment request', LIVE: 'Ask the provider for availability' } as Record<string, string>)[mode]
    ?? 'Contact the provider';
}

export async function discovery<T>(path: string, init?: RequestInit): Promise<{ data?: T; status: number }> {
  const base = process.env.ZIMEDIS_API_URL || 'http://127.0.0.1:8080';
  try {
    const response = await fetch(new URL(path, base), { ...init, cache: 'no-store', signal: AbortSignal.timeout(6000) });
    if (!response.ok) return { status: response.status };
    return { data: await response.json() as T, status: response.status };
  } catch {
    return { status: 503 };
  }
}
