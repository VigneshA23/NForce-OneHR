import { API_ORIGIN } from './config';
import type { SkillEntry, CertificateEntry, LearningEntry } from './profile';
const BASE = `${API_ORIGIN}/api/team`;

/** A skill the employee self-rated 1-5 on My Skills → Skill ratings (US-A07; backend SkillDtos.RatingResponse). */
export interface TeamSkillRatingEntry {
  skillId: string;
  skill: string;
  category: string;
  selfRating: number;
  managerRating: number | null;
}

/** One chip in the manager's Skills column: a Skills & Expertise entry or a 1-5 rated skill. */
export interface TeamSkillChip {
  key: string;
  name: string;
  /** Proficiency level name ("Advanced") for a profile skill; "4/5" for a rated one. */
  label: string;
  kind: 'profile' | 'rated';
}

/**
 * ONEHR-733: an employee can add a skill in two places (Skills & Expertise, and the 1-5 Skill
 * ratings card on My Skills), stored separately. The manager sees both, as one list: profile
 * skills first, then any rated skill not already listed there under the same name.
 */
export function teamSkillChips(skills: SkillEntry[], ratings: TeamSkillRatingEntry[] | undefined): TeamSkillChip[] {
  const chips: TeamSkillChip[] = skills.map(s => ({ key: `p-${s.id}`, name: s.skillName, label: s.proficiencyLevel, kind: 'profile' }));
  const seen = new Set(skills.map(s => s.skillName.trim().toLowerCase()));
  for (const r of ratings ?? []) {
    if (seen.has(r.skill.trim().toLowerCase())) continue;
    seen.add(r.skill.trim().toLowerCase());
    chips.push({ key: `r-${r.skillId}`, name: r.skill, label: `${r.selfRating}/5`, kind: 'rated' });
  }
  return chips;
}

export interface TeamGrowthData {
  employeeUserId: string;
  employeeName: string;
  skills: SkillEntry[];
  skillRatings?: TeamSkillRatingEntry[];
  certificates: CertificateEntry[];
  learningEntries: LearningEntry[];
}

export interface TeamGrowthSummary {
  employeeUserId: string;
  employeeName: string;
  employeeCode: string;
  skills: SkillEntry[];
  skillRatings?: TeamSkillRatingEntry[];
  certificates: CertificateEntry[];
  learningEntries: LearningEntry[];
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* non-JSON */ }
  if (!res.ok) throw new Error((body as { message?: string }).message ?? 'Request failed');
  return body as T;
}

// Manager's read-only window into a direct report's own Skills tab content — see
// TeamGrowthController/TeamGrowthService on the backend for the permission model.
export const teamGrowthApi = {
  get: (token: string, employeeUserId: string) =>
    fetch(`${BASE}/${employeeUserId}/growth`, { headers: { Authorization: `Bearer ${token}` } })
      .then(handle<TeamGrowthData>),

  listSummaries: (token: string) =>
    fetch(`${BASE}/growth`, { headers: { Authorization: `Bearer ${token}` } })
      .then(handle<TeamGrowthSummary[]>),
};
