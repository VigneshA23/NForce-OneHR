import { useCallback, useEffect, useState } from 'react';
import PageTitleBlock from '../components/PageTitleBlock';
import { Briefcase, CalendarRange, Check, Clock, Gauge, Info, Megaphone, Send, UserCheck, UserRound, Users, XCircle } from 'lucide-react';
import { useAuthStore } from '../store/authStore';
import { ConfirmModal } from '../components/helpContent/ContentFormModal';
import { hasPermission } from '../lib/permissions';
import { opportunitiesApi, type Candidate, type InterestedEmployee, type Opportunity } from '../api/opportunities';
import { skillsApi, type Skill } from '../api/skills';
import { projectsApi, type ProjectRecord } from '../api/projectAllocations';
import { card, Empty, ErrorBox, ghostBtn, inputStyle, labelStyle, primaryBtn, todayLocal } from './bench/ui';
import './benchOpportunities.css';

function PostForm({ token, skills, onPosted }: { token: string; skills: Skill[]; onPosted: () => void }) {
  const [title, setTitle] = useState('');
  const [weeks, setWeeks] = useState(4);
  const [positions, setPositions] = useState(1);
  const [skillIds, setSkillIds] = useState<string[]>([]);
  const [error, setError] = useState('');

  async function submit() {
    setError('');
    if (!title.trim()) { setError('Give the opportunity a title'); return; }
    if (!Number.isInteger(positions) || positions < 1 || positions > 100) { setError('Employees needed must be a whole number from 1 to 100'); return; }
    if (skillIds.length === 0) { setError('Pick at least one required skill'); return; }
    try {
      await opportunitiesApi.post(token, { title: title.trim(), durationWeeks: weeks, requiredSkillIds: skillIds, positions });
      setTitle(''); setSkillIds([]); setPositions(1); onPosted();
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to post the opportunity');
    }
  }

  return (
    <div style={{ ...card, marginBottom: 16 }}>
      <div className="nf-opp-head">
        <span className="nf-opp-ico"><Megaphone size={18} /></span>
        <div>
          <div style={{ fontSize: 16, fontWeight: 800, letterSpacing: '-.01em', color: 'var(--txt)' }}>Post an internal opportunity</div>
          <div style={{ fontSize: 12, color: 'var(--txt-mut)', marginTop: 3 }}>Describe the role, how long it runs, how many people and which skills it needs.</div>
        </div>
      </div>
      <div className="nf-opp-grid" style={{ display: 'grid', gridTemplateColumns: '2fr 1fr 1fr', gap: 14, marginBottom: 14 }}>
        <div><label style={labelStyle}>Role needed</label><input value={title} onChange={e => setTitle(e.target.value)} style={inputStyle} placeholder="e.g. Java developer for report automation" /></div>
        <div><label style={labelStyle}>Duration (weeks)</label><input type="number" min={1} value={weeks} onChange={e => setWeeks(Number(e.target.value))} style={inputStyle} /></div>
        <div><label style={labelStyle}>Employees needed</label><input type="number" min={1} max={100} value={positions} onChange={e => setPositions(Number(e.target.value))} style={inputStyle} /></div>
      </div>
      <label style={labelStyle}>Required skills</label>
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', marginBottom: 16 }}>
        {skills.length === 0 && <span style={{ fontSize: 12, color: 'var(--txt-dim)' }}>The skill taxonomy is empty — HR can add skills under Bench → Settings.</span>}
        {skills.map(s => {
          const on = skillIds.includes(s.id);
          return (
            <button key={s.id} type="button" aria-pressed={on} className={`nf-skill-chip${on ? ' is-on' : ''}`}
              onClick={() => setSkillIds(p => (on ? p.filter(x => x !== s.id) : [...p, s.id]))}>
              {on && <Check size={13} />}{s.skill}
            </button>
          );
        })}
      </div>
      <ErrorBox message={error} />
      <button type="button" style={{ ...primaryBtn(), display: 'inline-flex', alignItems: 'center', gap: 8 }} onClick={submit}><Send size={14} />Post opportunity</button>
    </div>
  );
}

function AssignPanel({ token, opp, onDone, onCancel }: { token: string; opp: Opportunity; onDone: (filled: boolean) => void; onCancel: () => void }) {
  const [candidates, setCandidates] = useState<Candidate[] | null>(null);
  const [projects, setProjects] = useState<ProjectRecord[]>([]);
  const [employeeId, setEmployeeId] = useState('');
  const [projectId, setProjectId] = useState('');
  const [capacity, setCapacity] = useState(100);
  const [start, setStart] = useState(() => todayLocal());
  const [end, setEnd] = useState('');
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  const [warning, setWarning] = useState('');

  useEffect(() => {
    opportunitiesApi.candidates(token, opp.id).then(setCandidates)
      .catch(e => { setCandidates([]); setError(e instanceof Error ? e.message : 'Failed to load employees on bench'); });
    projectsApi.list(token).then(p => setProjects(p.filter(x => x.status === 'ACTIVE'))).catch(() => setProjects([]));
  }, [token, opp.id, opp.assignedEmployees.length]);

  // The over-100% warning is only true for the values it was worked out from.
  useEffect(() => { setWarning(''); }, [employeeId, projectId, capacity, start, end]);

  async function submit() {
    setError('');
    if (!employeeId || !projectId) { setError('Choose an employee and a project'); return; }
    setSaving(true);
    try {
      const res = await opportunitiesApi.assign(token, opp.id, { employeeId, projectId, capacityPercent: capacity, startDate: start, endDate: end || undefined, confirm: !!warning });
      if (res.warning) { setWarning(res.warning); return; }
      setEmployeeId('');
      onDone(res.status === 'CLOSED');
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to assign');
    } finally {
      setSaving(false);
    }
  }

  const remaining = opp.positions - opp.assignedEmployees.length;
  const spanDays = start && end && end >= start ? Math.round((new Date(end).getTime() - new Date(start).getTime()) / 86400000) + 1 : null;

  return (
    <div className="nf-asg">
      <div className="nf-asg-head">
        <span className="nf-asg-ico"><UserCheck size={19} /></span>
        <div className="nf-asg-titles">
          <div className="nf-asg-title">Assign this opportunity</div>
          <div className="nf-asg-sub">{opp.title}</div>
        </div>
        <span className="nf-asg-count"><Users size={13} />{opp.assignedEmployees.length} of {opp.positions} assigned</span>
      </div>
      <div className="nf-asg-note">
        <Info size={15} />
        <span>This creates the project allocation and ends the employee's bench status together — if either fails, neither happens. The opportunity closes once all {opp.positions} position{opp.positions === 1 ? ' is' : 's are'} filled.</span>
      </div>
      <div className="nf-asg-body">
        <div className="nf-asg-sec">
          <div className="nf-asg-sec-h"><Users size={14} />Who and where</div>
          <div className="nf-asg-grid">
            <div>
              <label style={labelStyle}>Employee (on bench)</label>
              <select value={employeeId} onChange={e => setEmployeeId(e.target.value)} style={inputStyle}>
                <option value="">{!candidates ? 'Loading…' : candidates.length ? 'Select an employee' : 'Nobody is on bench'}</option>
                {candidates?.map(c => <option key={c.employeeId} value={c.employeeId}>{c.employeeName}{c.interested ? ' (interested)' : ''}</option>)}
              </select>
            </div>
            <div>
              <label style={labelStyle}>Project</label>
              <select value={projectId} onChange={e => setProjectId(e.target.value)} style={inputStyle}>
                <option value="">Select a project</option>
                {projects.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
              </select>
            </div>
          </div>
        </div>
        <div className="nf-asg-sec">
          <div className="nf-asg-sec-h"><CalendarRange size={14} />Allocation</div>
          <div className="nf-asg-grid nf-asg-grid--3">
            <div>
              <label style={labelStyle}>Capacity %</label>
              <input type="number" min={1} max={100} value={capacity} onChange={e => setCapacity(Number(e.target.value))} style={inputStyle} />
            </div>
            <div><label style={labelStyle}>Start</label><input type="date" min={projects.find(p => p.id === projectId)?.startDate} value={start} onChange={e => setStart(e.target.value)} style={inputStyle} /></div>
            <div><label style={labelStyle}>End (optional)</label><input type="date" value={end} onChange={e => setEnd(e.target.value)} style={inputStyle} /></div>
          </div>
          <div className="nf-asg-chips">
            <span><Gauge size={13} />{capacity || 0}% of their time</span>
            <span><Clock size={13} />Opportunity runs {opp.durationWeeks} week{opp.durationWeeks === 1 ? '' : 's'}</span>
            {spanDays !== null && <span><CalendarRange size={13} />{spanDays} day{spanDays === 1 ? '' : 's'} selected</span>}
          </div>
        </div>
        {warning && (
          <div role="alert" className="nf-asg-warn">{warning} Lower the capacity, or assign anyway.</div>
        )}
        <ErrorBox message={error} />
      </div>
      <div className="nf-asg-foot">
        <button type="button" style={ghostBtn} onClick={onCancel}>{opp.assignedEmployees.length ? 'Done' : 'Cancel'}</button>
        <button type="button" style={primaryBtn(saving)} disabled={saving} onClick={submit}>{saving ? 'Assigning…' : warning ? 'Assign anyway' : remaining > 1 ? 'Assign' : 'Assign & close'}</button>
      </div>
    </div>
  );
}

/** US-A10/A11/A12: internal opportunities — post (HR/Manager), express interest (benched), assign (HR), close (HR or poster). */
export default function BenchOpportunitiesPage() {
  const token = useAuthStore(s => s.token) ?? '';
  // V241 — the permissions OpportunityController requires, seeded to the old role sets:
  // CREATE to Manager/HR Admin/Super Admin, APPROVE (assign, close any) to HR Admin/Super Admin.
  const permissions = useAuthStore(s => s.permissions);
  const canPost = hasPermission(permissions, 'opportunities', 'CREATE', 'ALL');
  const canAssign = hasPermission(permissions, 'opportunities', 'APPROVE', 'ALL');
  const [closing, setClosing] = useState<Opportunity | null>(null);

  const [opps, setOpps] = useState<Opportunity[] | null>(null);
  const [skills, setSkills] = useState<Skill[]>([]);
  const [error, setError] = useState('');
  const [assigning, setAssigning] = useState<string | null>(null);
  const [expanded, setExpanded] = useState<string | null>(null);
  const [interests, setInterests] = useState<InterestedEmployee[]>([]);

  const load = useCallback(() => {
    opportunitiesApi.list(token).then(setOpps).catch(e => setError(e instanceof Error ? e.message : 'Failed to load opportunities'));
  }, [token]);

  useEffect(() => { load(); skillsApi.taxonomy(token).then(setSkills).catch(() => undefined); }, [token, load]);

  async function interest(id: string) {
    setError('');
    try { await opportunitiesApi.expressInterest(token, id); load(); }
    catch (e) { setError(e instanceof Error ? e.message : 'Failed to express interest'); }
  }

  async function toggleInterests(id: string) {
    if (expanded === id) { setExpanded(null); return; }
    setExpanded(id);
    setInterests(await opportunitiesApi.interests(token, id).catch(() => []));
  }

  return (
    <div>
      <PageTitleBlock card icon={Briefcase} style={{ marginBottom: 14 }}>
        <h1 style={{ fontSize: 20, fontWeight: 700, color: 'var(--txt)', margin: 0, fontFamily: 'Inter, sans-serif' }}>Internal Opportunities</h1>
        <p style={{ margin: '4px 0 0', color: 'var(--txt-mut)', fontSize: 13 }}>
          Short-term internal roles, shown only to employees currently on bench.
        </p>
      </PageTitleBlock>

      {canPost && <PostForm token={token} skills={skills} onPosted={load} />}
      <ErrorBox message={error} />

      {!opps ? <Empty>Loading…</Empty> : opps.length === 0 ? (
        <div style={card}><Empty>{canPost ? 'No opportunities posted yet' : 'There are no open opportunities for you right now. Opportunities are shown to employees who are on bench.'}</Empty></div>
      ) : (
        <div style={{ display: 'grid', gap: 12 }}>
          {opps.map(o => (
            <div key={o.id} style={card} className="nf-opp-card">
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 14, flexWrap: 'wrap' }}>
                <div style={{ display: 'flex', gap: 14, minWidth: 0, flex: 1 }}>
                  <span className="nf-opp-ico nf-opp-ico--lg"><Briefcase size={20} /></span>
                  <div style={{ minWidth: 0 }}>
                    <div style={{ fontSize: 16, fontWeight: 800, letterSpacing: '-.01em', color: 'var(--txt)' }}>{o.title}</div>
                    <div className="nf-opp-meta">
                      <span><Clock size={13} />{o.durationWeeks} week{o.durationWeeks === 1 ? '' : 's'}</span>
                      <span><UserRound size={13} />posted by {o.postedBy ?? 'unknown'}</span>
                      <span><Users size={13} />{o.assignedEmployees.length} of {o.positions} assigned</span>
                      {o.assignedEmployees.length > 0 && <span><UserCheck size={13} />assigned to {o.assignedEmployees.join(', ')}</span>}
                    </div>
                    <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                      {o.requiredSkills.map(s => <span key={s} className="nf-skill-tag">{s}</span>)}
                    </div>
                  </div>
                </div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                  <span className={`nf-opp-status${o.status === 'OPEN' ? ' is-open' : ''}`}>{o.status}</span>
                  {canPost && <button type="button" style={{ ...ghostBtn, display: 'inline-flex', alignItems: 'center', gap: 6 }} onClick={() => toggleInterests(o.id)}><Users size={14} />{o.interestCount} interested</button>}
                  {!canPost && o.status === 'OPEN' && (
                    <button type="button" style={primaryBtn(o.interested)} disabled={o.interested} onClick={() => interest(o.id)}>
                      {o.interested ? 'Interest sent' : "I'm interested"}
                    </button>
                  )}
                  {canAssign && o.status === 'OPEN' && <button type="button" style={primaryBtn()} onClick={() => setAssigning(o.id)}>Assign…</button>}
                  {o.status === 'OPEN' && (canAssign || (canPost && o.postedByMe)) && (
                    <button type="button" style={{ ...ghostBtn, display: 'inline-flex', alignItems: 'center', gap: 6 }} onClick={() => setClosing(o)}><XCircle size={14} />Close</button>
                  )}
                </div>
              </div>
              {expanded === o.id && (
                <div className="nf-opp-interests">
                  {interests.length === 0 ? <span style={{ color: 'var(--txt-dim)' }}>Nobody has expressed interest yet.</span>
                    : interests.map(i => <div key={i.employeeId} className="nf-opp-person"><Users size={13} />{i.employeeName}</div>)}
                </div>
              )}
              {assigning === o.id && <AssignPanel token={token} opp={o} onCancel={() => setAssigning(null)} onDone={filled => { if (filled) setAssigning(null); load(); }} />}
            </div>
          ))}
        </div>
      )}
      {closing && (
        <ConfirmModal
          title="Close opportunity"
          body={<>Close <b>{closing.title}</b> without filling {closing.assignedEmployees.length ? 'the remaining positions' : 'it'}? Anyone already assigned stays assigned, and employees who expressed interest are notified. A closed opportunity cannot be reopened.</>}
          confirmLabel="Close opportunity"
          danger
          onConfirm={async () => { await opportunitiesApi.close(token, closing.id); setAssigning(null); load(); }}
          onClose={() => setClosing(null)}
        />
      )}
    </div>
  );
}
