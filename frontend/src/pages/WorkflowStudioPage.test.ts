import { describe, expect, it } from 'vitest';
import {
  evaluateConditionLocally, validateRuleForm, stagesFromForm, EMPTY_FORM, type RuleFormValues,
} from './WorkflowStudioPage';
import type { ApprovalRuleMetadata } from '../api/workflowRules';
import { defaultExtraStages, extraStageOptions, unmatchedClaimsWarning } from '../lib/approvalRuleForm';

const metadata: ApprovalRuleMetadata = {
  requestTypes: ['EXPENSE'],
  conditionFieldsByRequestType: { EXPENSE: ['AMOUNT'] },
  operators: ['>', '>=', '<', '<=', '='],
  approvalRoles: ['MANAGER', 'HR_ADMIN', 'SUPER_ADMIN'],
};

describe('evaluateConditionLocally', () => {
  it('below threshold is false', () => {
    expect(evaluateConditionLocally(300, '>', 500)).toBe(false);
  });
  it('exactly at threshold with > is false', () => {
    expect(evaluateConditionLocally(500, '>', 500)).toBe(false);
  });
  it('just above threshold with > is true', () => {
    expect(evaluateConditionLocally(501, '>', 500)).toBe(true);
  });
  it('well above threshold with > is true', () => {
    expect(evaluateConditionLocally(750, '>', 500)).toBe(true);
  });
  it('>= includes the boundary', () => {
    expect(evaluateConditionLocally(500, '>=', 500)).toBe(true);
    expect(evaluateConditionLocally(499.99, '>=', 500)).toBe(false);
  });
  it('handles decimal amounts', () => {
    expect(evaluateConditionLocally(500.01, '>', 500)).toBe(true);
    expect(evaluateConditionLocally(499.99, '>', 500)).toBe(false);
  });
  it('handles zero and negative amounts', () => {
    expect(evaluateConditionLocally(0, '>', 500)).toBe(false);
    expect(evaluateConditionLocally(-50, '>', 500)).toBe(false);
  });
  it('unrecognized operator is false, never throws', () => {
    expect(evaluateConditionLocally(1000, '!=', 500)).toBe(false);
  });
});

describe('stagesFromForm', () => {
  it('always includes MANAGER first', () => {
    const values: RuleFormValues = { ...EMPTY_FORM, secondApprovalRoles: [] };
    expect(stagesFromForm(values)).toEqual(['MANAGER']);
  });
  it('appends selected second-approval roles after MANAGER', () => {
    const values: RuleFormValues = { ...EMPTY_FORM, secondApprovalRoles: ['HR_ADMIN'] };
    expect(stagesFromForm(values)).toEqual(['MANAGER', 'HR_ADMIN']);
  });
  it('never duplicates MANAGER even if present in the selection', () => {
    const values: RuleFormValues = { ...EMPTY_FORM, secondApprovalRoles: ['MANAGER', 'HR_ADMIN'] };
    expect(stagesFromForm(values)).toEqual(['MANAGER', 'HR_ADMIN']);
  });
  it('orders HR Admin before Super Admin regardless of tick order', () => {
    const values: RuleFormValues = { ...EMPTY_FORM, secondApprovalRoles: ['SUPER_ADMIN', 'HR_ADMIN'] };
    expect(stagesFromForm(values)).toEqual(['MANAGER', 'HR_ADMIN', 'SUPER_ADMIN']);
  });
});

describe('payroll rules', () => {
  const payroll: ApprovalRuleMetadata = {
    ...metadata, requestTypes: ['EXPENSE', 'PAYROLL_RUN'], conditionFieldsByRequestType: { EXPENSE: ['AMOUNT'], PAYROLL_RUN: ['TOTAL_NET'] },
  };
  const values: RuleFormValues = {
    ruleName: 'Large payroll', requestType: 'PAYROLL_RUN', conditionField: 'TOTAL_NET', operator: '>', conditionValue: '5000000',
    secondApprovalRoles: defaultExtraStages('PAYROLL_RUN'),
  };
  it('starts with HR Admin, never Manager, which the server refuses for a payroll run', () => {
    expect(stagesFromForm(values)).toEqual(['HR_ADMIN', 'SUPER_ADMIN']);
    expect(validateRuleForm(values, payroll)).toEqual([]);
  });
  it('may stop at HR Admin, and offers only Super Admin on top', () => {
    expect(stagesFromForm({ ...values, secondApprovalRoles: [] })).toEqual(['HR_ADMIN']);
    expect(validateRuleForm({ ...values, secondApprovalRoles: [] }, payroll)).toEqual([]);
    expect(validateRuleForm({ ...values, secondApprovalRoles: ['HR_ADMIN'] }, payroll)).toHaveLength(1);
    expect(extraStageOptions('PAYROLL_RUN', ['MANAGER', 'HR_ADMIN', 'SUPER_ADMIN', 'FINANCE_TEAM'])).toEqual(['SUPER_ADMIN']);
    expect(extraStageOptions('EXPENSE', ['MANAGER', 'HR_ADMIN', 'SUPER_ADMIN'])).toEqual(['HR_ADMIN', 'SUPER_ADMIN']);
  });
});

describe('the warning about claims an expense rule does not match', () => {
  it('names the amounts that lose the second approval', () => {
    expect(unmatchedClaimsWarning('EXPENSE', '>', '500')).toContain('500 or less');
    expect(unmatchedClaimsWarning('EXPENSE', '>=', '500')).toContain('less than 500');
    expect(unmatchedClaimsWarning('EXPENSE', '<', '500')).toContain('500 or more');
    expect(unmatchedClaimsWarning('EXPENSE', '=', '500')).toContain('other than 500');
    expect(unmatchedClaimsWarning('EXPENSE', '>', '')).toContain('this amount or less');
  });
  it('is only about expenses', () => {
    expect(unmatchedClaimsWarning('PAYROLL_RUN', '>', '500')).toBeNull();
    expect(unmatchedClaimsWarning('LEAVE', '>', '5')).toBeNull();
  });
});

describe('validateRuleForm', () => {
  const valid: RuleFormValues = {
    ruleName: 'Second approval above $500', requestType: 'EXPENSE', conditionField: 'AMOUNT',
    operator: '>', conditionValue: '500', secondApprovalRoles: ['HR_ADMIN'],
  };

  it('accepts a fully valid rule', () => {
    expect(validateRuleForm(valid, metadata)).toEqual([]);
  });

  it('rejects a missing rule name', () => {
    const errors = validateRuleForm({ ...valid, ruleName: '' }, metadata);
    expect(errors).toContain('Rule name is required');
  });

  it('rejects an unsupported request type', () => {
    const errors = validateRuleForm({ ...valid, requestType: 'LEAVE' }, metadata);
    expect(errors.some(e => e.includes('Unsupported request type'))).toBe(true);
  });

  it('rejects an invalid condition field for the request type', () => {
    const errors = validateRuleForm({ ...valid, conditionField: 'InvalidCategoryName' }, metadata);
    expect(errors.some(e => e.includes('Invalid condition field'))).toBe(true);
  });

  it('rejects an invalid operator', () => {
    const errors = validateRuleForm({ ...valid, operator: '!=' }, metadata);
    expect(errors.some(e => e.includes('Invalid operator'))).toBe(true);
  });

  it('rejects an empty condition value', () => {
    const errors = validateRuleForm({ ...valid, conditionValue: '' }, metadata);
    expect(errors).toContain('Condition value is required');
  });

  it('rejects a non-numeric condition value', () => {
    const errors = validateRuleForm({ ...valid, conditionValue: 'abc' }, metadata);
    expect(errors.some(e => e.includes('valid number'))).toBe(true);
  });

  it('rejects a negative condition value', () => {
    const errors = validateRuleForm({ ...valid, conditionValue: '-100' }, metadata);
    expect(errors).toContain('Condition value cannot be negative');
  });

  it('rejects MANAGER selected as a second-approval role (it is always implicit)', () => {
    const errors = validateRuleForm({ ...valid, secondApprovalRoles: ['MANAGER'] }, metadata);
    expect(errors.some(e => e.includes('MANAGER is always included'))).toBe(true);
  });

  it('requires at least one second-approval role', () => {
    const errors = validateRuleForm({ ...valid, secondApprovalRoles: [] }, metadata);
    expect(errors.some(e => e.includes('second-approval role'))).toBe(true);
    expect(errors.length).toBeGreaterThan(0);
  });
});
