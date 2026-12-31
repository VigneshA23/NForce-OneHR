import { beforeEach, describe, expect, it, vi } from 'vitest';
import { approveLeaveItem, rejectLeaveItem } from './leaveDecision';
import { leaveApi } from '../api/leave';

vi.mock('../api/leave', () => ({
  leaveApi: { approve: vi.fn(), reject: vi.fn(), approveCancellation: vi.fn(), rejectCancellation: vi.fn() },
}));

describe('deciding a leave row', () => {
  beforeEach(() => vi.clearAllMocks());

  it('a request to cancel leave goes to the cancellation action, never to the leave one', () => {
    approveLeaveItem({ id: 'c1', leaveCancellation: true }, 't');
    rejectLeaveItem({ id: 'c2', leaveCancellation: true }, 'busy week', 't');
    expect(leaveApi.approveCancellation).toHaveBeenCalledWith('c1', 't');
    expect(leaveApi.rejectCancellation).toHaveBeenCalledWith('c2', 'busy week', 't');
    expect(leaveApi.approve).not.toHaveBeenCalled();
    expect(leaveApi.reject).not.toHaveBeenCalled();
  });

  it('an ordinary leave request keeps the leave action', () => {
    approveLeaveItem({ id: 'l1' }, 't');
    rejectLeaveItem({ id: 'l2', leaveCancellation: false }, 'no', 't');
    expect(leaveApi.approve).toHaveBeenCalledWith('l1', 't');
    expect(leaveApi.reject).toHaveBeenCalledWith('l2', 'no', 't');
    expect(leaveApi.approveCancellation).not.toHaveBeenCalled();
  });
});
