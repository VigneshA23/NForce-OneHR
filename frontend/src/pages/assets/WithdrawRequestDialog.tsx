import { useState } from 'react';
import type { AssetRequestResponse } from '../../api/assets';
import { Modal, BtnPrimary, BtnGhost } from './shared';

/** Confirms withdrawing an asset request. `onConfirm` reports its own success or failure. */
export function WithdrawRequestDialog({ request, onConfirm, onClose }: {
  request: AssetRequestResponse;
  onConfirm: () => Promise<void>;
  onClose: () => void;
}) {
  const [busy, setBusy] = useState(false);

  async function confirm() {
    setBusy(true);
    await onConfirm();
    onClose();
  }

  return (
    <Modal title="Withdraw Request" onClose={() => { if (!busy) onClose(); }}>
      <p style={{ fontSize: 13, color: 'var(--txt-mut)', margin: '0 0 16px' }}>
        Withdraw your {request.categoryName} request?
      </p>
      <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
        <BtnGhost onClick={() => { if (!busy) onClose(); }}>Cancel</BtnGhost>
        <BtnPrimary onClick={confirm} disabled={busy}>{busy ? 'Withdrawing…' : 'Withdraw'}</BtnPrimary>
      </div>
    </Modal>
  );
}
