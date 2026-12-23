import { useEffect, useState, type ReactNode } from 'react';
import { useNavigate } from 'react-router-dom';
import { FileSpreadsheet } from 'lucide-react';
import { useAuthStore } from '../../store/authStore';
import { payrollApi, type PayrollOutcome } from '../../api/payroll';
import { panelStyle, labelStyle, fmtCurrency, SectionHead, BtnGhost } from './payrollShared';

function Card({ title, cta, onCta, children }: { title: string; cta?: string; onCta?: () => void; children: ReactNode }) {
  return (
    <div style={{ ...panelStyle, padding: '16px 18px', display: 'flex', flexDirection: 'column', gap: 10 }}>
      <div style={{ fontWeight: 800, color: 'var(--txt)' }}>{title}</div>
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(110px, 1fr))', gap: 10 }}>{children}</div>
      {cta && <button type="button" onClick={onCta} style={{ alignSelf: 'flex-start', background: 'none', border: 'none', padding: 0, color: 'var(--brand)', fontWeight: 700, cursor: 'pointer', fontSize: 13 }}>{cta} →</button>}
    </div>
  );
}

function Stat({ label, value }: { label: string; value: string | number }) {
  return <div><div style={labelStyle}>{label}</div><div style={{ fontSize: 17, fontWeight: 800, color: 'var(--txt)' }}>{value}</div></div>;
}

/** PRK-07 - Payroll Outcome: shown under a LOCKED run. */
export function PayrollOutcomeSection({ runId }: { runId: string }) {
  const token = useAuthStore(s => s.token)!;
  const navigate = useNavigate();
  const [o, setO] = useState<PayrollOutcome | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    payrollApi.outcome(runId, token).then(setO).catch(e => setError(e instanceof Error ? e.message : 'Failed to load the payroll outcome'));
  }, [runId, token]);

  return (
    <section style={{ marginTop: 18 }} aria-label="Payroll Outcome">
      <SectionHead title="Payroll Outcome" action={<BtnGhost onClick={() => navigate(`/payroll-runs/${runId}/review`)}><FileSpreadsheet size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />View Pay Register</BtnGhost>} />
      {error && <div style={{ color: 'var(--txt-mut)' }}>{error}</div>}
      {!o && !error && <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>}
      {o && (
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(300px, 1fr))', gap: 14 }}>
          <Card title="Manage Payslips" cta="Manage payslips and F&F Statements" onCta={() => navigate(`/payroll-runs/${runId}/outcome/payslips`)}>
            <Stat label="No. of employees" value={o.payslips.employees} />
            <Stat label="Payslips released" value={o.payslips.released} />
            <Stat label="Payslips on hold" value={o.payslips.onHold} />
          </Card>
          <Card title="Employee Payables" cta="Manage payments" onCta={() => navigate(`/payroll-runs/${runId}/outcome/payments`)}>
            <Stat label="Employees to be paid" value={o.payables.toBePaid} />
            <Stat label="Bank Transfer" value={o.payables.bankTransfer} />
            <Stat label="Cheques" value={o.payables.cheque} />
            <Stat label="Cash" value={o.payables.cash} />
          </Card>
          <Card title="Income Tax (TDS)">
            <Stat label="No. of employees" value={o.tds.employees} />
            <Stat label="Income Tax" value={fmtCurrency(o.tds.incomeTax)} />
            <Stat label="Surcharge" value={fmtCurrency(o.tds.surcharge)} />
            <Stat label="Cess" value={fmtCurrency(o.tds.cess)} />
          </Card>
          <Card title="Provident Fund">
            <Stat label="No. of employees" value={o.pf.employees} />
            <Stat label="Employee share" value={fmtCurrency(o.pf.employeeShare)} />
            <Stat label="Employer share" value={fmtCurrency(o.pf.employerShare)} />
          </Card>
          {o.professionalTax && (
            <Card title="Professional Tax">
              <Stat label="No. of employees" value={o.professionalTax.employees} />
              <Stat label="Tax payable" value={fmtCurrency(o.professionalTax.taxPayable)} />
            </Card>
          )}
          {o.esi && (
            <Card title="ESI">
              <Stat label="No. of employees" value={o.esi.employees} />
              <Stat label="Employee share" value={fmtCurrency(o.esi.employeeShare)} />
              <Stat label="Employer share" value={fmtCurrency(o.esi.employerShare)} />
            </Card>
          )}
          {o.lwf && (
            <Card title="Labour Welfare Fund">
              <Stat label="No. of employees" value={o.lwf.employees} />
              <Stat label="Employee share" value={fmtCurrency(o.lwf.employeeShare)} />
              <Stat label="Employer share" value={fmtCurrency(o.lwf.employerShare)} />
            </Card>
          )}
        </div>
      )}
    </section>
  );
}
