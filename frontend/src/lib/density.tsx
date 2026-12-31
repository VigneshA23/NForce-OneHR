import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import { useAuthStore } from '../store/authStore';
import { userScopedKey } from './userScopedStorageKey';

// "Density" preference: a data attribute on <html> that index.css uses to tighten or loosen the padding of
// tables, dashboard tiles and the page itself. Kept per user in this browser, like the theme colour.

export const DENSITIES = ['Compact', 'Comfortable', 'Spacious'] as const;
export type Density = typeof DENSITIES[number];

const STORAGE_KEY = 'onehr.density';

/** Comfortable is how the app has always looked, and stays the default for anything unknown. */
export function toDensity(stored: string | null): Density {
  return (DENSITIES as readonly string[]).includes(stored ?? '') ? (stored as Density) : 'Comfortable';
}

function readStored(): Density {
  try { return toDensity(window.localStorage.getItem(userScopedKey(STORAGE_KEY))); } catch { return 'Comfortable'; }
}

function apply(density: Density) {
  document.documentElement.setAttribute('data-density', density.toLowerCase());
}

const DensityContext = createContext<{ density: Density; setDensity: (d: Density) => void }>({
  density: 'Comfortable', setDensity: () => {},
});

export function DensityProvider({ children }: { children: ReactNode }) {
  const [density, setState] = useState<Density>(readStored);
  const email = useAuthStore((s) => s.user?.email);

  function setDensity(next: Density) {
    try { window.localStorage.setItem(userScopedKey(STORAGE_KEY), next); } catch { /* best effort */ }
    setState(next);
  }

  // Another person signing in on the same tab gets their own choice, not the previous one's.
  useEffect(() => { setState(readStored()); }, [email]);
  useEffect(() => { apply(density); }, [density]);

  return <DensityContext.Provider value={{ density, setDensity }}>{children}</DensityContext.Provider>;
}

// eslint-disable-next-line react-refresh/only-export-components
export function useDensity() {
  return useContext(DensityContext);
}
