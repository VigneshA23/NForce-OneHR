import { useEffect, useRef, useState } from 'react';
import { Sparkles, Copy, RefreshCw, ShieldCheck } from 'lucide-react';
import { SkillsCard } from './SkillsCard';
import { PreviewChrome, PreviewSection } from '../../penalization/PreviewChrome';

/**
 * ============================================================================
 *  MOCK / VISUAL PREVIEW - NOT CONNECTED TO ANY BACKEND
 * ============================================================================
 *  US-A07 defect: the same skill could be added several times with different proficiency levels.
 *   - The REAL "Skills & Expertise" card from Employee Services, My Skills.
 *   - The sample server below behaves like the backend: adding a skill that is already listed is refused, and
 *     so is editing an entry onto another listed skill. Add Skill offers to update the listed entry instead.
 *    /skills-ui-preview
 */

const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 16, boxShadow: '0 1px 2px rgba(0,0,0,.05), 0 12px 28px -18px rgba(0,0,0,.25)' };

const STEPS = [
  { icon: Copy, title: 'One entry per skill', text: 'JavaScript can be listed only once, whatever the level.' },
  { icon: RefreshCw, title: 'Already listed? Update it', text: 'Picking a skill you already have shows its current level and offers to update it. Nothing changes until you save.' },
  { icon: ShieldCheck, title: 'Edits are checked too', text: 'Editing one entry onto a skill you already list is refused with a clear message.' },
];

const SKILLS = [
  { id: 'sk-js', name: 'JavaScript', category: 'Programming Language', aliases: [] },
  { id: 'sk-java', name: 'Java', category: 'Programming Language', aliases: [] },
  { id: 'sk-py', name: 'Python', category: 'Programming Language', aliases: [] },
  { id: 'sk-sql', name: 'SQL', category: 'Database', aliases: [] },
];
const LEVELS = ['Beginner', 'Intermediate', 'Advanced', 'Expert'].map((name, i) => ({ id: 'lv-' + name, name, sortOrder: i + 1, description: null }));

interface Row { id: string; skillId: string; skillName: string; proficiencyLevelId: string; proficiencyLevel: string; createdAt: string; updatedAt: string }

function makeBackend() {
  const state = { rows: [] as Row[], n: 0 };
  const json = (b: unknown, status = 200) => new Response(JSON.stringify(b), { status, headers: { 'Content-Type': 'application/json' } });
  const level = (id: string) => LEVELS.find(l => l.id === id)!;
  const skill = (id: string) => SKILLS.find(s => s.id === id)!;
  function handle(url: string, method: string, body?: string): Response | null {
    if (/\/api\/org\/talent\/skills\/active/.test(url)) return json(SKILLS);
    if (/\/api\/org\/talent\/proficiency-levels\/active/.test(url)) return json(LEVELS);
    if (/\/api\/org\/talent\/skill-requests\/mine/.test(url)) return json([]);
    if (/\/api\/opportunities$/.test(url)) return json([]);
    const m = url.match(/\/api\/profile\/skills(?:\/([^/?]+))?$/);
    if (!m) return null;
    if (method === 'GET') return json(state.rows);
    const now = new Date().toISOString();
    if (method === 'POST') {
      const p = JSON.parse(body ?? '{}') as { skillId: string; proficiencyLevelId: string };
      const s = skill(p.skillId), l = level(p.proficiencyLevelId);
      const existing = state.rows.find(r => r.skillId === s.id);
      if (existing) return json({ message: `"${s.name}" is already in your skills. Edit that entry to change its proficiency.` }, 400);
      const row: Row = { id: 'e' + (++state.n), skillId: s.id, skillName: s.name, proficiencyLevelId: l.id, proficiencyLevel: l.name, createdAt: now, updatedAt: now };
      state.rows.push(row); return json(row, 201);
    }
    if (m[1] && method === 'PUT') {
      const p = JSON.parse(body ?? '{}') as { skillId: string; proficiencyLevelId: string };
      const s = skill(p.skillId), l = level(p.proficiencyLevelId);
      if (state.rows.some(r => r.skillId === s.id && r.id !== m[1])) return json({ message: `"${s.name}" is already in your skills. Edit that entry to change its proficiency.` }, 400);
      const row = state.rows.find(r => r.id === m[1])!;
      Object.assign(row, { skillId: s.id, skillName: s.name, proficiencyLevelId: l.id, proficiencyLevel: l.name, updatedAt: now });
      return json(row);
    }
    if (m[1] && method === 'DELETE') { state.rows = state.rows.filter(r => r.id !== m[1]); return new Response(null, { status: 204 }); }
    return null;
  }
  return { handle };
}

export default function SkillsPreview() {
  const backend = useRef(makeBackend());
  const [ready, setReady] = useState(false);

  useEffect(() => {
    const prev = window.fetch;
    window.fetch = ((input: RequestInfo | URL, init?: RequestInit) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      const res = backend.current.handle(String(input), method, typeof init?.body === 'string' ? init.body : undefined);
      return res ? Promise.resolve(res) : prev(input, init);
    }) as typeof window.fetch;
    setReady(true);
    return () => { window.fetch = prev; };
  }, []);

  return (
    <PreviewChrome story="US-A07" title="My Skills: one entry per skill" icon={Sparkles}
      subtitle="An employee lists a skill once. Choosing it again offers to update its level."
      stats={[{ label: 'Duplicates', value: 'Prevented' }, { label: 'Add again', value: 'Offers update' }, { label: 'Edit onto another', value: 'Refused' }]}>
      <PreviewSection n={1} title="How it works" hint="Three rules, enforced by the server.">
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(min(100%, 220px), 1fr))', gap: 12 }}>
          {STEPS.map(s => (
            <div key={s.title} style={{ ...card, padding: 16 }}>
              <div style={{ width: 36, height: 36, borderRadius: 10, display: 'flex', alignItems: 'center', justifyContent: 'center', color: 'var(--brand)', background: 'color-mix(in srgb, var(--brand) 12%, var(--panel))' }}><s.icon size={18} aria-hidden /></div>
              <div style={{ fontSize: 14, fontWeight: 700, margin: '10px 0 4px' }}>{s.title}</div>
              <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', lineHeight: 1.5 }}>{s.text}</div>
            </div>
          ))}
        </div>
      </PreviewSection>

      <PreviewSection n={2} title="Skills & Expertise" hint="The real card. Add JavaScript, then try to add it again.">
        <div style={{ ...card, padding: 16 }}>{ready && <SkillsCard token="mock" />}</div>
      </PreviewSection>
    </PreviewChrome>
  );
}
