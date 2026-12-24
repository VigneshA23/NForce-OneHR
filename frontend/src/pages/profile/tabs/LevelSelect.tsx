import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Check, ChevronDown } from 'lucide-react';
import { FieldLabel, INPUT_STYLE, dropdownPlacement } from '../shared';

export const CURRENT_LEVEL_MESSAGE = 'This is your current proficiency level';

/**
 * Proficiency level dropdown. A native select cannot reliably explain why an option is unavailable, so this one
 * draws its own list: `current` stays visible but cannot be picked, and says why on hover or keyboard focus.
 */
export function LevelSelect({ value, onChange, options, current }: {
  value: string;
  onChange: (level: string) => void;
  options: string[];
  /** The level the entry already has, or null when every level can be picked. */
  current: string | null;
}) {
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(-1);
  const [anchor, setAnchor] = useState<DOMRect | null>(null);
  const [tip, setTip] = useState<DOMRect | null>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const listRef = useRef<HTMLDivElement>(null);
  const id = useId();
  const listShown = open && anchor !== null;

  useEffect(() => {
    if (!open) return;
    function onOutside(e: MouseEvent) {
      const t = e.target as Node;
      if (!triggerRef.current?.contains(t) && !listRef.current?.contains(t)) setOpen(false);
    }
    document.addEventListener('mousedown', onOutside);
    return () => document.removeEventListener('mousedown', onOutside);
  }, [open]);

  // Follows the field while the dialog scrolls, and places the message by the highlighted current level.
  useLayoutEffect(() => {
    if (!open) { setTip(null); return; }
    const measure = () => {
      if (triggerRef.current) setAnchor(triggerRef.current.getBoundingClientRect());
      const row = listRef.current?.querySelectorAll('[role="option"]')[active];
      setTip(row && options[active] === current ? row.getBoundingClientRect() : null);
    };
    measure();
    window.addEventListener('scroll', measure, true);
    window.addEventListener('resize', measure);
    return () => {
      window.removeEventListener('scroll', measure, true);
      window.removeEventListener('resize', measure);
    };
  }, [open, listShown, active, options, current]);

  function toggle(next: boolean) {
    setOpen(next);
    setActive(-1);
  }

  function pick(level: string) {
    if (level === current) return;
    onChange(level);
    toggle(false);
  }

  function onKeyDown(e: React.KeyboardEvent) {
    if (e.key === 'Tab') { toggle(false); return; }
    if (e.key === 'Escape' && open) { e.stopPropagation(); toggle(false); return; }
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      const step = e.key === 'ArrowDown' ? 1 : -1;
      const from = open && active >= 0 ? active : options.indexOf(value) - step;
      setOpen(true);
      setActive(Math.max(0, Math.min(options.length - 1, from + step)));
      return;
    }
    if ((e.key === 'Enter' || e.key === ' ') && open && active >= 0) {
      e.preventDefault();
      pick(options[active]);
    }
  }

  return (
    <div>
      <FieldLabel>Proficiency Level</FieldLabel>
      <div style={{ position: 'relative' }}>
        <button
          ref={triggerRef} type="button" role="combobox" aria-label="Proficiency Level" aria-haspopup="listbox"
          aria-expanded={open} aria-controls={open ? `${id}-list` : undefined}
          aria-activedescendant={open && active >= 0 ? `${id}-${active}` : undefined}
          onClick={() => toggle(!open)} onKeyDown={onKeyDown}
          className="nf-level-trigger" style={{ ...INPUT_STYLE, fontFamily: 'inherit', textAlign: 'left', cursor: 'pointer' }}
        >
          {value || 'Select…'}
        </button>
        <ChevronDown className="nf-ss-chev" size={13} aria-hidden
          style={{ position: 'absolute', right: 10, top: '50%', transform: 'translateY(-50%)', color: 'var(--txt-dim)', pointerEvents: 'none' }} />
      </div>
      {open && anchor && createPortal(
        // Keeps focus on the field, so the keyboard still works after a click on the current level.
        <div ref={listRef} id={`${id}-list`} role="listbox" aria-label="Proficiency Level" style={dropdownPlacement(anchor)}
          onMouseDown={e => e.preventDefault()}>
          {options.map((level, i) => {
            const isCurrent = level === current;
            return (
              <div
                key={level} id={`${id}-${i}`} role="option" aria-selected={level === value} aria-disabled={isCurrent}
                aria-description={isCurrent ? CURRENT_LEVEL_MESSAGE : undefined}
                onClick={() => pick(level)}
                // Not onMouseEnter: a list opened by keyboard under a resting pointer would lose its highlight.
                onMouseMove={() => setActive(i)} onMouseLeave={() => setActive(-1)}
                style={{
                  display: 'flex', alignItems: 'center', gap: 8, padding: '9px 12px', fontSize: 13,
                  color: isCurrent ? 'var(--txt-dim)' : 'var(--txt)', cursor: isCurrent ? 'not-allowed' : 'pointer',
                  background: active === i && !isCurrent ? 'var(--raised)' : 'none',
                }}
              >
                <span style={{ flex: 1 }}>{level}</span>
                {isCurrent
                  ? <span style={{ fontSize: 11, fontWeight: 600 }}>Current</span>
                  : level === value && <Check size={13} color="var(--brand)" aria-hidden />}
              </div>
            );
          })}
        </div>,
        document.body
      )}
      {open && tip && createPortal(
        <div role="tooltip" style={{
          position: 'fixed', left: tip.left + tip.width / 2, top: tip.top - 6, transform: 'translate(-50%, -100%)', zIndex: 1101,
          padding: '6px 10px', borderRadius: 6, background: 'var(--txt)', color: 'var(--panel)', fontSize: 12, fontWeight: 500,
          whiteSpace: 'nowrap', pointerEvents: 'none', boxShadow: '0 4px 14px rgba(0,0,0,.3)',
        }}>
          {CURRENT_LEVEL_MESSAGE}
        </div>,
        document.body
      )}
    </div>
  );
}
