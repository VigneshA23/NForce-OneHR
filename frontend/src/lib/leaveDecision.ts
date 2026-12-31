import { leaveApi } from '../api/leave';
import type { ApprovalItem } from '../api/approvalCenter';

type LeaveItem = Pick<ApprovalItem, 'id' | 'leaveCancellation'>;

/** A LEAVE queue row is either a leave request or a request to cancel approved leave (its id is then the
 *  cancellation's), and each has its own approve / reject endpoint. */
export function approveLeaveItem(item: LeaveItem, token: string) {
  return item.leaveCancellation ? leaveApi.approveCancellation(item.id, token) : leaveApi.approve(item.id, token);
}

export function rejectLeaveItem(item: LeaveItem, reason: string, token: string) {
  return item.leaveCancellation ? leaveApi.rejectCancellation(item.id, reason, token) : leaveApi.reject(item.id, reason, token);
}
