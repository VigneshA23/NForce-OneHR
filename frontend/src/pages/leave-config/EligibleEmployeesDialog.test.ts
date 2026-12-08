import { describe, expect, it } from 'vitest';
import type { EligibleEmployee } from '../../api/leave';
import { eligibleSheetRows, matchesSearch } from './EligibleEmployeesDialog';

const departments = [{ id: 'd1', name: 'Engineering' }];
const locations = [{ id: 'l1', name: 'Hyderabad' }];
const asha: EligibleEmployee = {
  userId: 'u1', name: 'Asha Rao', employeeCode: 'NF-001', gender: 'Female', maritalStatus: 'Married', grade: 'G3',
  employmentType: 'FULL_TIME', departmentId: 'd1', locationId: 'l1', joiningDate: '2024-04-01', alwaysIncluded: false,
};

describe('eligible employees list (LV-06)', () => {
  it('searches name, code, department and location', () => {
    expect(matchesSearch(asha, 'asha', departments, locations)).toBe(true);
    expect(matchesSearch(asha, 'nf-001', departments, locations)).toBe(true);
    expect(matchesSearch(asha, 'engin', departments, locations)).toBe(true);
    expect(matchesSearch(asha, 'hyder', departments, locations)).toBe(true);
    expect(matchesSearch(asha, 'pune', departments, locations)).toBe(false);
    expect(matchesSearch(asha, '  ', departments, locations)).toBe(true);
  });

  it('exports the facts the rule looks at, with names for ids', () => {
    expect(eligibleSheetRows([{ ...asha, alwaysIncluded: true }], departments, locations)).toEqual([{
      'Employee Code': 'NF-001', 'Employee Name': 'Asha Rao', Department: 'Engineering', Location: 'Hyderabad',
      Gender: 'Female', 'Marital Status': 'Married', Grade: 'G3', 'Employment Type': 'Full time',
      'Date of Joining': '2024-04-01', 'Always Included': 'Yes',
    }]);
  });
});
