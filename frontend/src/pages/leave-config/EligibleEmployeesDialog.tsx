import { useEffect, useMemo, useState } from 'react';
import * as XLSX from 'xlsx';
import { leaveConfigApi, type EligibilityConfig, type EligibleEmployee } from '../../api/leave';
import { autoSizeColumns } from '../../lib/xlsxColumns';
import { EmployeeAvatar } from '../../components/EmployeeAvatar';
import { Badge, Dialog, Table, errMsg, fmtDate, hintS, inputS, secondaryBtn, tdS } from './leaveConfigUi';
import { employmentLabel, type NamedOption } from './AppliesTo';

const HEADERS = ['Employee Code', 'Employee Name', 'Department', 'Location', 'Gender', 'Marital Status', 'Grade',
  'Employment Type', 'Date of Joining', 'Always Included'] as const;

/** One row of the exported sheet, columns as {@link HEADERS}. */
export function eligibleSheetRows(people: EligibleEmployee[], departments: NamedOption[], locations: NamedOption[]) {
  const name = (list: NamedOption[], id: string | null) => (id ? list.find(x => x.id === id)?.name ?? '' : '');
  return people.map(p => ({
    'Employee Code': p.employeeCode ?? '',
    'Employee Name': p.name,
    Department: name(departments, p.departmentId),
    Location: name(locations, p.locationId),
    Gender: p.gender ?? '',
    'Marital Status': p.maritalStatus ?? '',
    Grade: p.grade ?? '',
    'Employment Type': p.employmentType ? employmentLabel(p.employmentType) : '',
    'Date of Joining': p.joiningDate ?? '',
    'Always Included': p.alwaysIncluded ? 'Yes' : '',
  }));
}

/** Matches the search against name, code, department and location. */
export function matchesSearch(p: EligibleEmployee, query: string, departments: NamedOption[], locations: NamedOption[]): boolean {
  const q = query.trim().toLowerCase();
  if (!q) return true;
  const dept = departments.find(d => d.id === p.departmentId)?.name ?? '';
  const loc = locations.find(l => l.id === p.locationId)?.name ?? '';
  return [p.name, p.employeeCode ?? '', dept, loc].some(v => v.toLowerCase().includes(q));
}

/**
 * LV-06: the employees an "applies to" rule (as currently set in the editor, saved or not) covers today, with the
 * facts the rule looks at, so HR can check it before saving. Exports to Excel.
 */
export function EligibleEmployeesDialog({ config, typeName, departments, locations, token, onClose }: {
  config: EligibilityConfig; typeName?: string; departments: NamedOption[]; locations: NamedOption[]; token: string;
  onClose(): void;
}) {
  const [people, setPeople] = useState<EligibleEmployee[] | null>(null);
  const [error, setError] = useState('');
  const [query, setQuery] = useState('');

  useEffect(() => {
    let live = true;
    leaveConfigApi.eligibleEmployees(config, token)
      .then(r => { if (live) setPeople(r); })
      .catch(e => { if (live) setError(errMsg(e)); });
    return () => { live = false; };
  }, [config, token]);

  const shown = useMemo(() => (people ?? []).filter(p => matchesSearch(p, query, departments, locations)),
    [people, query, departments, locations]);
  const nameOf = (list: NamedOption[], id: string | null) => (id ? list.find(x => x.id === id)?.name ?? '–' : '–');

  function exportSheet() {
    if (!people) return;
    const rows = eligibleSheetRows(shown, departments, locations);
    const headers = [...HEADERS];
    const ws = XLSX.utils.json_to_sheet(rows, { header: headers });
    autoSizeColumns(ws, rows, headers);
    const wb = XLSX.utils.book_new();
    XLSX.utils.book_append_sheet(wb, ws, 'Employees');
    const stem = (typeName ?? 'leave-type').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '');
    XLSX.writeFile(wb, `${stem}-applies-to.xlsx`);
  }

  return (
    <Dialog title={typeName ? `Who ${typeName} applies to` : 'Who this applies to'} width={960} onClose={onClose}>
      <p style={hintS}>
        Current employees these rules cover today, as set in the editor (saved or not). Employees held back today by minimum
        service or probation aren't listed.
      </p>
      <div style={{ display: 'flex', gap: 10, alignItems: 'center', flexWrap: 'wrap', marginBottom: 12 }}>
        <input style={{ ...inputS, maxWidth: 320 }} placeholder="Search name, code, department or location" value={query}
          aria-label="Search employees" onChange={e => setQuery(e.target.value)} />
        <span style={{ fontSize: 12.5, color: 'var(--txt-mut)', flex: 1 }}>
          {people ? `${shown.length}${query.trim() ? ` of ${people.length}` : ''} employee${(query.trim() ? people.length : shown.length) === 1 ? '' : 's'}` : ''}
        </span>
        <button type="button" style={secondaryBtn} disabled={!people || shown.length === 0} onClick={exportSheet}>Export to Excel</button>
      </div>
      {error && <div role="alert" style={{ color: 'var(--risk)', fontSize: 12.5, marginBottom: 10 }}>{error}</div>}
      {!people && !error && <p style={hintS}>Loading…</p>}
      {people && (
        <div style={{ maxHeight: '55vh', overflowY: 'auto' }} data-testid="eligible-employees">
          <Table head={['Employee', 'Department', 'Location', 'Gender', 'Marital status', 'Grade', 'Employment type', 'Joined']}
            empty={shown.length === 0 && (people.length === 0 ? 'No current employee matches these rules.' : 'No one matches the search.')}>
            {shown.map(p => (
              <tr key={p.userId}>
                <td style={tdS}>
                  <span style={{ display: 'inline-flex', alignItems: 'center', gap: 8 }}>
                    <EmployeeAvatar userId={p.userId} name={p.name} size={24} fontSize={10} />
                    <span>
                      <span style={{ color: 'var(--txt)', fontWeight: 600 }}>{p.name}</span>
                      {p.employeeCode && <span style={{ color: 'var(--txt-dim)' }}> · {p.employeeCode}</span>}
                      {p.alwaysIncluded && <span style={{ marginLeft: 6 }}><Badge tone="info">Always included</Badge></span>}
                    </span>
                  </span>
                </td>
                <td style={tdS}>{nameOf(departments, p.departmentId)}</td>
                <td style={tdS}>{nameOf(locations, p.locationId)}</td>
                <td style={tdS}>{p.gender ?? '–'}</td>
                <td style={tdS}>{p.maritalStatus ?? '–'}</td>
                <td style={tdS}>{p.grade ?? '–'}</td>
                <td style={tdS}>{p.employmentType ? employmentLabel(p.employmentType) : '–'}</td>
                <td style={tdS}>{p.joiningDate ? fmtDate(p.joiningDate) : '–'}</td>
              </tr>
            ))}
          </Table>
        </div>
      )}
    </Dialog>
  );
}
