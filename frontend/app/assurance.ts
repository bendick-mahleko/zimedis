import { discovery } from './discovery';

export const assurancePath = '/api/v1/assurance';

export type Bulletin = {
  rankingVersion: string;
  provinces: string[];
  incidents: { id: string; service: string; severity: string; state: string; title: string; message: string; updated_at: string }[];
  releases: { version: string; summary: string; published_at: string }[];
};

export async function bulletin() {
  return (await discovery<Bulletin>(`${assurancePath}/bulletin`)).data;
}
