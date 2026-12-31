import { useEffect, useState } from 'react';
import ReasonConfirmDialog from './ReasonConfirmDialog';
import { registerHighRiskPrompt, type HighRiskItem } from '../lib/highRisk';

interface Pending {
  items: HighRiskItem[];
  message: string;
  initialReason?: string;
  resolve: (reason: string | null) => void;
}

/**
 * Mounted once in the app: the dialog behind lib/highRisk's withHighRiskConfirm. When the backend answers a
 * change with 428 (high-risk: fenced or high-sensitivity permissions, the Super Admin role, governance), this
 * shows what the change touches and asks for the reason the change is then re-sent with.
 */
export default function HighRiskConfirmHost() {
  const [pending, setPending] = useState<Pending | null>(null);

  useEffect(() => {
    registerHighRiskPrompt((items, message, initialReason) =>
      new Promise<string | null>(resolve => setPending({ items, message, initialReason, resolve })));
    return () => registerHighRiskPrompt(null);
  }, []);

  if (!pending) return null;
  const close = (reason: string | null) => {
    pending.resolve(reason);
    setPending(null);
  };
  return (
    <ReasonConfirmDialog
      title="Confirm a high-risk change"
      message={<>{pending.message} It is recorded with your reason, and the Account Owners are notified.</>}
      items={pending.items}
      initialReason={pending.initialReason}
      confirmLabel="Confirm change"
      onConfirm={reason => close(reason)}
      onClose={() => close(null)}
    />
  );
}
