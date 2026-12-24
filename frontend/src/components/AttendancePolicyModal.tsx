import { useEffect, useState } from 'react';
import { Info, X, ShieldCheck, Clock, Home, Pencil, FileText, Laptop, Hourglass } from 'lucide-react';
import '../pages/attendanceModals.css';
import { TabBar } from './TabBar';
import { getMyCurrentPolicy, type PenalizationPolicy } from '../api/penalizationPolicy';
import { attendanceRequestApi, type WfhPolicy } from '../api/attendanceRequests';
import { regularizationApi, type RegularizationBalance } from '../api/attendance';
import { earlyGoingBlocks, excessBreakBlocks, timeTrackingBlocks, type PolicyBlock } from '../lib/attendancePolicyText';

/**
 * Section 25: the Penalisation Policy tab is now driven by the employee's own real resolved
 * policy (GET /api/penalization-policy/my-current — PenalizationPolicyResolutionService's normal
 * allocation → legacy → org-default priority, the same one the attendance engine itself uses),
 * not hardcoded copy that could silently contradict whatever HR actually configured.
 *
 * The Time Tracking tab reads the employee's own rules too: Work From Home and Partial Day from the
 * WFH policy in effect for them today, regularization from the same balance the request form shows.
 * The wording is built in lib/attendancePolicyText.
 *
 * Layout is a full-page takeover (not a small centered dialog) matching Keka's reference —
 * see nf-attpolicy-* rules in index.css for the mobile breakpoint.
 */

const DEDUCTION_PERIOD_LABEL: Record<string, string> = { DAY: 'day', WEEK: 'week', MONTH: 'month' };

function leaveOrderBullets(policy: PenalizationPolicy): PolicyBlock[] {
  if (policy.basicInfo.deductionMethod !== 'PAID_LEAVE') {
    return [{ type: 'text', text: 'Penalties under this policy are deducted as Loss of Pay.' }];
  }
  return [
    { type: 'text', text: 'Penalties are deducted from your leave balance in this priority order:' },
    { type: 'bullets', items: policy.basicInfo.leavePriorityOrder.length > 0 ? policy.basicInfo.leavePriorityOrder : ['Not configured'] },
    { type: 'text', text: 'Once every configured leave type is exhausted, the remaining amount is deducted as Loss of Pay.' },
  ];
}

function noAttendanceBlocks(policy: PenalizationPolicy): PolicyBlock[] {
  const na = policy.noAttendance;
  if (!na.enabled) {
    return [{ type: 'heading', text: 'No Attendance' }, { type: 'text', text: 'Not currently enabled under your policy.' }];
  }
  const blocks: PolicyBlock[] = [
    { type: 'heading', text: 'No Attendance' },
    { type: 'text', text: `You will be penalized ${na.deductionDays ?? '-'} day(s) for every day with no recorded attendance.` },
  ];
  if (policy.basicInfo.bufferPeriodDays) {
    blocks.push({ type: 'callout', text: `You have a buffer period of ${policy.basicInfo.bufferPeriodDays} day(s) to regularize your attendance before the penalization applies.` });
  }
  return blocks;
}

function lateArrivalBlocks(policy: PenalizationPolicy): PolicyBlock[] {
  const la = policy.lateArrival;
  if (!la.enabled) {
    return [{ type: 'heading', text: 'Late Arrival' }, { type: 'text', text: 'Not currently enabled under your policy.' }];
  }
  const blocks: PolicyBlock[] = [{ type: 'heading', text: 'Late Arrival' }];
  if (la.basis === 'TOTAL_HOURS') {
    // Only this basis still consults the policy's own grace period server-side — the
    // NUMBER_OF_INCIDENTS basis below is governed entirely by the employee's assigned Shift's own
    // allowed-late privilege (there is exactly one allowed-late grace now, not a second one here).
    if (la.gracePeriodMinutes != null) {
      blocks.push({ type: 'callout', text: `You have a grace period of ${la.gracePeriodMinutes} minute(s) beyond which your arrival is considered late.` });
    }
    blocks.push({ type: 'text', text: `Once your total late minutes in a ${la.exemptPeriod.toLowerCase()} exceed ${la.allowedHours ?? '-'} hour(s), a penalty applies based on the tier your total falls into:` });
    if (la.lateHoursTiers.length > 0) {
      blocks.push({ type: 'bullets', items: la.lateHoursTiers.map(t => `More than ${t.thresholdHours} total hour(s) late: ${t.deductionDays} day(s) penalty`) });
    }
  } else {
    const perShifts = la.deductionPerShifts && la.deductionPerShifts > 1 ? la.deductionPerShifts : 1;
    const rateText = perShifts > 1
      ? `you will be penalized ${la.deductionDays ?? '-'} day(s) for every ${perShifts} incident(s) beyond that`
      : `you will be penalized ${la.deductionDays ?? '-'} day(s) for every incident beyond that`;
    blocks.push({ type: 'text', text: `You can arrive late ${la.exemptCount ?? 0} time(s) per ${la.exemptPeriod.toLowerCase()} without penalty, ${rateText}.` });
  }
  if (la.ignoreWhenEffectiveHoursMetEnabled) {
    blocks.push({ type: 'callout', text: 'If your required effective hours are still met for the day, that day is not penalized for late arrival.' });
  }
  if (policy.basicInfo.bufferPeriodDays) {
    blocks.push({ type: 'callout', text: `You have a buffer period of ${policy.basicInfo.bufferPeriodDays} day(s) to regularize your attendance before the penalization applies.` });
  }
  return blocks;
}

function workHoursShortageBlocks(policy: PenalizationPolicy): PolicyBlock[] {
  const whs = policy.workHoursShortage;
  if (!whs.enabled) {
    return [{ type: 'heading', text: 'Work Hours' }, { type: 'text', text: 'Not currently enabled under your policy.' }];
  }
  const basisLabel = whs.deductionBasis === 'GROSS_HOURS' ? 'gross hours' : 'effective hours';
  const periodLabel = DEDUCTION_PERIOD_LABEL[whs.deductionPeriod] ?? whs.deductionPeriod.toLowerCase();
  const blocks: PolicyBlock[] = [
    { type: 'heading', text: 'Work Hours' },
    { type: 'text', text: `You will be penalized based on the shortage of ${basisLabel} against your shift, evaluated per ${periodLabel}:` },
  ];
  if (whs.tiers.length > 0) {
    blocks.push({ type: 'bullets', items: whs.tiers.map(t => `${t.deductionDays} day(s) penalty if ${basisLabel} are less than ${t.thresholdPercent}% of shift hours`) });
  }
  if (!whs.applyPenaltyForLateArrivalEnabled) {
    blocks.push({ type: 'text', text: 'If both Late Arrival and Work Hours Shortage occur the same day, only the Work Hours Shortage penalty applies.' });
  }
  if (policy.basicInfo.bufferPeriodDays) {
    blocks.push({ type: 'callout', text: `You have a buffer period of ${policy.basicInfo.bufferPeriodDays} day(s) to regularize your attendance before the penalization applies.` });
  }
  return blocks;
}

function missingLogsBlocks(policy: PenalizationPolicy): PolicyBlock[] {
  const ml = policy.missingLogs;
  if (!ml.enabled) {
    return [{ type: 'heading', text: 'Missing Swipes' }, { type: 'text', text: 'Not currently enabled under your policy.' }];
  }
  const perShifts = ml.deductionMode === 'IRRESPECTIVE' ? null : (ml.deductionPerShifts && ml.deductionPerShifts > 1 ? ml.deductionPerShifts : 1);
  const rateText = ml.deductionMode === 'IRRESPECTIVE'
    ? `you will be penalized ${ml.deductionDays ?? '-'} day(s) once for the period`
    : perShifts && perShifts > 1
      ? `you will be penalized ${ml.deductionDays ?? '-'} day(s) for every ${perShifts} occurrence(s) beyond that`
      : `you will be penalized ${ml.deductionDays ?? '-'} day(s) for every occurrence beyond that`;
  const blocks: PolicyBlock[] = [
    { type: 'heading', text: 'Missing Swipes' },
    { type: 'text', text: `You can have ${ml.exemptDays ?? 0} missing-swipe day(s) per ${ml.exemptPeriod.toLowerCase()} without penalty, ${rateText}.` },
  ];
  if (policy.basicInfo.bufferPeriodDays) {
    blocks.push({ type: 'callout', text: `You have a buffer period of ${policy.basicInfo.bufferPeriodDays} day(s) to regularize your attendance before the penalization applies.` });
  }
  return blocks;
}

function buildPenalisationBlocks(policy: PenalizationPolicy): PolicyBlock[] {
  return [
    { type: 'callout', text: `This policy is effective from ${new Date(policy.effectiveFrom).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' })}.` },
    ...leaveOrderBullets(policy),
    ...noAttendanceBlocks(policy),
    ...lateArrivalBlocks(policy),
    ...earlyGoingBlocks(policy),
    ...workHoursShortageBlocks(policy),
    ...missingLogsBlocks(policy),
    ...excessBreakBlocks(policy),
  ];
}

/** Groups the flat block list into one card per heading (blocks before the first heading stay as an intro). */
function groupBlocks(blocks: PolicyBlock[]): { heading: string | null; blocks: PolicyBlock[] }[] {
  const groups: { heading: string | null; blocks: PolicyBlock[] }[] = [];
  for (const b of blocks) {
    if (b.type === 'heading') groups.push({ heading: b.text, blocks: [] });
    else if (groups.length === 0) groups.push({ heading: null, blocks: [b] });
    else groups[groups.length - 1].blocks.push(b);
  }
  return groups;
}

const todayIsoDate = () => { const d = new Date(); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`; };

function headingIcon(text: string): React.ComponentType<{ size?: number }> {
  const t = text.toLowerCase();
  if (t.includes('check-in')) return Laptop;
  if (t.includes('work from home') || t.includes('wfh')) return Home;
  if (t.includes('regulariz')) return Pencil;
  if (t.includes('late') || t.includes('early')) return Clock;
  if (t.includes('break') || t.includes('partial day')) return Hourglass;
  if (t.includes('hour')) return Hourglass;
  if (t.includes('swipe')) return Pencil;
  return FileText;
}

function PolicyBlockBody({ block }: { block: PolicyBlock }) {
  if (block.type === 'callout') {
    return <div className="nf-ap-callout"><Info size={15} /><span>{block.text}</span></div>;
  }
  if (block.type === 'bullets') {
    return <ul className="nf-ap-list">{block.items.map((item, i) => <li key={i}>{item}</li>)}</ul>;
  }
  if (block.type === 'heading') return null;
  return <p>{block.text}</p>;
}

type PolicyTab = 'PENALISATION' | 'TIME_TRACKING';

export function AttendancePolicyModal({ token, onClose }: { token: string; onClose: () => void }) {
  const [tab, setTab] = useState<PolicyTab>('PENALISATION');
  const [policy, setPolicy] = useState<PenalizationPolicy | null>(null);
  const [loadState, setLoadState] = useState<'loading' | 'ready' | 'error'>('loading');

  useEffect(() => {
    let cancelled = false;
    setLoadState('loading');
    getMyCurrentPolicy(token)
      .then((p) => { if (!cancelled) { setPolicy(p); setLoadState('ready'); } })
      .catch(() => { if (!cancelled) setLoadState('error'); });
    return () => { cancelled = true; };
  }, [token]);

  // undefined = still loading, null = could not be read (that part then says so instead of guessing).
  const [wfhPolicy, setWfhPolicy] = useState<WfhPolicy | null | undefined>(undefined);
  const [regularization, setRegularization] = useState<RegularizationBalance | null | undefined>(undefined);
  useEffect(() => {
    let cancelled = false;
    attendanceRequestApi.wfhPolicy(todayIsoDate(), token)
      .then((p) => { if (!cancelled) setWfhPolicy(p.policy); }).catch(() => { if (!cancelled) setWfhPolicy(null); });
    regularizationApi.balance(token)
      .then((b) => { if (!cancelled) setRegularization(b); }).catch(() => { if (!cancelled) setRegularization(null); });
    return () => { cancelled = true; };
  }, [token]);

  let penalisationBlocks: PolicyBlock[];
  if (loadState === 'loading') {
    penalisationBlocks = [{ type: 'text', text: 'Loading your attendance policy…' }];
  } else if (loadState === 'error') {
    penalisationBlocks = [{ type: 'text', text: 'Could not load your attendance policy right now. Please try again later.' }];
  } else if (!policy) {
    penalisationBlocks = [{ type: 'text', text: 'No attendance penalization policy has been configured for your organization yet.' }];
  } else {
    penalisationBlocks = buildPenalisationBlocks(policy);
  }
  const blocks = tab === 'PENALISATION' ? penalisationBlocks : timeTrackingBlocks(wfhPolicy, regularization);

  // This is a full-page takeover that covers the viewport, but the Attendance page behind it
  // stays in the DOM and keeps document.body scrollable — without this, the body's native
  // scrollbar and this modal's own .nf-attpolicy-content scrollbar both render at the same
  // right edge, showing as two scrollbars. Restores whatever overflow value was there before
  // (rather than assuming ''), so it can't clobber a lock some other component already set.
  useEffect(() => {
    const previous = document.body.style.overflow;
    document.body.style.overflow = 'hidden';

    return () => {
      document.body.style.overflow = previous;
    };
  }, []);

  const groups = groupBlocks(blocks);

  return (
    <div className="nf-attpolicy-overlay" style={{ position: 'fixed', inset: 0, background: 'var(--shell)', zIndex: 500, display: 'flex', flexDirection: 'column' }}>
      {/* Header + tabs stay pinned while the long policy text scrolls beneath them. */}
      <div className="nf-attpolicy-sticky" style={{ position: 'sticky', top: 0, background: 'linear-gradient(120deg, color-mix(in srgb, var(--brand) 9%, var(--shell)) 0%, var(--shell) 70%)', borderBottom: '1px solid var(--line)', zIndex: 1 }}>
        <div className="nf-attpolicy-header nf-ap-hero">
          <span className="nf-am-ico"><ShieldCheck size={24} /></span>
          <div style={{ flex: 1, minWidth: 0 }}>
            <div className="nf-ap-title">Attendance Policy</div>
            <div className="nf-ap-sub">The rules that apply to your attendance, at a glance.</div>
          </div>
          <button onClick={onClose} aria-label="Close" className="nf-am-x">
            <X size={16} />
          </button>
        </div>
        {/* Sits directly on the sticky header's bottom border, so no rule of its own. */}
        <TabBar
          className="nf-attpolicy-tabs"
          ariaLabel="Policy"
          style={{ padding: '0 32px', boxShadow: 'none' }}
          active={tab}
          onChange={setTab}
          tabs={[
            { key: 'PENALISATION', label: 'Penalisation Policy' },
            { key: 'TIME_TRACKING', label: 'Time Tracking Policy' },
          ]}
        />
      </div>

      {/* Scrollable body — one card per policy section. */}
      <div className="nf-attpolicy-content" style={{ flex: 1, overflowY: 'auto', padding: '28px 32px 56px' }}>
        <div className="nf-ap-wrap">
          {groups.map((g, i) => {
            if (g.heading === null) {
              return <div key={i}>{g.blocks.map((b, j) => b.type === 'text' ? <p key={j} className="nf-ap-lead">{b.text}</p> : <PolicyBlockBody key={j} block={b} />)}</div>;
            }
            const Icon = headingIcon(g.heading);
            return (
              <section key={i} className="nf-ap-card">
                <div className="nf-ap-card-hd">
                  <span className="nf-ap-card-ico"><Icon size={17} /></span>
                  <h3>{g.heading}</h3>
                </div>
                {g.blocks.map((b, j) => <PolicyBlockBody key={j} block={b} />)}
              </section>
            );
          })}
        </div>
      </div>
    </div>
  );
}
