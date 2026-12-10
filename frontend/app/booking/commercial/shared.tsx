export type Flags = Partial<Record<'SUBSCRIPTIONS' | 'PAYMENTS' | 'NAVIGATION' | 'OUTREACH' | 'EXTERNAL_SCHEDULE' | 'REVIEWS', boolean>>;

const notices: Record<string, string> = {
  saved: 'Your request was recorded.',
  input: 'Check the form values and try again.',
  login: 'Sign in again to continue.',
  forbidden: 'You need permission to perform this action. Staff actions require MFA.',
  missing: 'The resource is unavailable.',
  conflict: 'The record or service status changed. Review the current details before retrying.',
  unavailable: 'This action is temporarily unavailable.',
};

export function CommercialNotice({ value }: { value: string }) {
  return Object.hasOwn(notices, value) ? <p className="card" role="status">{notices[value]}</p> : null;
}
