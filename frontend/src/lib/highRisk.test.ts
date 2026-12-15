import { describe, expect, it, vi } from 'vitest';
import {
  HighRiskCancelledError, HighRiskConfirmationError, confirmationQuery, highRiskErrorFrom, kindLabel, reasonProblem,
  registerHighRiskPrompt, withHighRiskConfirm,
} from './highRisk';

const body = {
  message: 'This change is high-risk.',
  code: 'HIGH_RISK_CONFIRMATION_REQUIRED',
  items: [{ key: 'payroll:VIEW:ALL', label: 'Payroll · VIEW (ALL)', kind: 'FENCED' }],
};

describe('highRiskErrorFrom', () => {
  it('recognises only a 428 with the confirmation code', () => {
    const e = highRiskErrorFrom(428, body);
    expect(e).toBeInstanceOf(HighRiskConfirmationError);
    expect(e?.items[0].key).toBe('payroll:VIEW:ALL');
    expect(highRiskErrorFrom(403, body)).toBeNull();
    expect(highRiskErrorFrom(428, { message: 'x' })).toBeNull();
    expect(highRiskErrorFrom(428, null)).toBeNull();
  });

  it('ignores malformed items', () => {
    expect(highRiskErrorFrom(428, { ...body, items: [null, 3, { label: 'no key' }] })?.items).toEqual([]);
  });
});

describe('reasonProblem', () => {
  it('needs 10..500 characters after trimming', () => {
    expect(reasonProblem('   too short ')).not.toBeNull();
    expect(reasonProblem('Finance runs payroll now')).toBeNull();
    expect(reasonProblem('x'.repeat(501))).not.toBeNull();
  });
});

describe('withHighRiskConfirm', () => {
  it('passes through a call that needs no confirmation', async () => {
    const call = vi.fn().mockResolvedValue('ok');
    await expect(withHighRiskConfirm(call, { prompt: vi.fn() })).resolves.toBe('ok');
    expect(call).toHaveBeenCalledTimes(1);
    expect(call).toHaveBeenCalledWith();
  });

  it('asks for a reason on 428 and re-sends once with the confirmation', async () => {
    const call = vi.fn()
      .mockRejectedValueOnce(highRiskErrorFrom(428, body))
      .mockResolvedValueOnce('saved');
    const prompt = vi.fn().mockResolvedValue('  Finance runs payroll now  ');

    await expect(withHighRiskConfirm(call, { prompt, initialReason: 'draft' })).resolves.toBe('saved');
    expect(prompt).toHaveBeenCalledWith(body.items, body.message, 'draft');
    expect(call).toHaveBeenLastCalledWith({ reason: 'Finance runs payroll now', confirmHighRisk: true });
  });

  it('cancelling sends nothing more', async () => {
    const call = vi.fn().mockRejectedValue(highRiskErrorFrom(428, body));
    await expect(withHighRiskConfirm(call, { prompt: vi.fn().mockResolvedValue(null) })).rejects.toBeInstanceOf(HighRiskCancelledError);
    expect(call).toHaveBeenCalledTimes(1);
  });

  it('never confirms silently when no dialog is registered', async () => {
    registerHighRiskPrompt(null);
    const call = vi.fn().mockRejectedValue(highRiskErrorFrom(428, body));
    await expect(withHighRiskConfirm(call)).rejects.toBeInstanceOf(HighRiskConfirmationError);
    expect(call).toHaveBeenCalledTimes(1);
  });

  it('other errors are passed on untouched', async () => {
    const call = vi.fn().mockRejectedValue(new Error('Access denied'));
    await expect(withHighRiskConfirm(call, { prompt: vi.fn() })).rejects.toThrow('Access denied');
  });

  it('uses the registered dialog by default', async () => {
    const prompt = vi.fn().mockResolvedValue('Reason long enough');
    registerHighRiskPrompt(prompt);
    const call = vi.fn().mockRejectedValueOnce(highRiskErrorFrom(428, body)).mockResolvedValueOnce(1);
    await withHighRiskConfirm(call);
    expect(prompt).toHaveBeenCalled();
    registerHighRiskPrompt(null);
  });
});

describe('helpers', () => {
  it('labels kinds and builds the DELETE query', () => {
    expect(kindLabel('FENCED')).toBe('Fenced by Account Owner');
    expect(kindLabel('SUPER_ADMIN')).toBe('Super Admin role');
    expect(confirmationQuery()).toBe('');
    expect(confirmationQuery({ reason: 'a b&c', confirmHighRisk: true })).toBe('&reason=a%20b%26c&confirmHighRisk=true');
  });
});
