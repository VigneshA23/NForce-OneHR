import type { MouseEvent } from 'react';

/** Opens the native date or time picker when anywhere in the field is clicked, not only the small calendar icon. */
export const openPicker = (e: MouseEvent<HTMLInputElement>) => {
  try { e.currentTarget.showPicker?.(); } catch { /* the browser may refuse; the field stays editable */ }
};
