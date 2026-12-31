import { useEffect, useId, useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Eye, EyeOff, AlertCircle, Lock, ArrowRight } from 'lucide-react';
import { authApi, LoginLockedError, LoginRejectedError } from '../../api/auth';
import { useAuthStore } from '../../store/authStore';
import { consumeSessionMessage } from '../../lib/authFetch';
import wordmarkUrl from '../../assets/nforce-wordmark.png';
import { SignInConfetti } from './SignInConfetti';
import { refreshIfStale } from '../../lib/versionCheck';
import { LOCK_STORAGE_KEY, lockedUntil as lockEndFor, parseLocks, withLock, withoutLock, type AccountLocks } from '../../lib/accountLock';
import '../login.css';

// "NForce One" in the surrounding text colour, "HR" in brand red.
function BrandName() {
  return <>NForce One<i className="nf-lg-hr">HR</i></>;
}

// UI convenience only (Remember me): prefills the email field, never the password or a token.
const REMEMBER_EMAIL_KEY = 'onehr:rememberEmail';

function readStoredLocks(): AccountLocks {
  try { return parseLocks(localStorage.getItem(LOCK_STORAGE_KEY), Date.now()); } catch { return {}; }
}

function storeLocks(locks: AccountLocks) {
  try {
    if (Object.keys(locks).length) localStorage.setItem(LOCK_STORAGE_KEY, JSON.stringify(locks));
    else localStorage.removeItem(LOCK_STORAGE_KEY);
  } catch { /* storage unavailable */ }
}

// Whole hours only, rounded up so the count only ever drops on an hour boundary and never
// reads "0 hours" while still locked (e.g. 4h0m0s -> "4 hours", 59s left -> still "1 hour").
function formatRemainingLockTime(lockedUntilIso: string): string {
  const msRemaining = new Date(lockedUntilIso).getTime() - Date.now();
  const hours = Math.max(1, Math.ceil(msRemaining / (1000 * 60 * 60)));
  return `Please try again after ${hours} ${hours === 1 ? 'hour' : 'hours'}.`;
}

export default function Login() {
  const navigate   = useNavigate();
  const setAuth    = useAuthStore((s) => s.setAuth);
  const clearAuth  = useAuthStore((s) => s.clearAuth);
  const emailId    = useId();
  const passId     = useId();
  const errorId    = useId();
  const rememberMeId = useId();

  const [email,      setEmail]      = useState('');
  const [password,   setPassword]   = useState('');
  const [showPass,   setShowPass]   = useState(false);
  const [rememberMe, setRememberMe] = useState(false);
  // A password-change/session-invalidation redirect (see lib/authFetch.ts) leaves a one-shot
  // message here for this exact banner to pick up on first render.
  const [error,      setError]      = useState<string | null>(() => consumeSessionMessage());
  const [submitting, setSubmitting] = useState(false);
  // Brief "signed in" confirmation (green tick + confetti) shown on the button before moving on to the app.
  const [signedIn, setSignedIn] = useState(false);
  const [locks,      setLocks]      = useState<AccountLocks>(readStoredLocks);
  const emailRef = useRef<HTMLInputElement>(null);
  const passRef  = useRef<HTMLInputElement>(null);

  // The notice is about the account being typed, never about the browser.
  const lockEnd = lockEndFor(locks, email, Date.now());
  // Forces a re-render each tick so the displayed "N hours remaining" count stays current —
  // the value itself is always recomputed fresh from the lock's end vs Date.now(), never stored.
  const [, setTick] = useState(0);

  // Also what takes the notice down once the lock runs out while the page is left open.
  useEffect(() => {
    if (!lockEnd) return;
    const displayTicker = window.setInterval(() => setTick((t) => t + 1), 30_000);
    return () => window.clearInterval(displayTicker);
  }, [lockEnd]);

  function updateLocks(next: AccountLocks) {
    storeLocks(next);
    setLocks(next);
  }

  // Browser autofill after a refresh fills the DOM without a change event; pick it up so state matches.
  useEffect(() => {
    const t = window.setTimeout(() => {
      const dom = passRef.current?.value;
      if (dom) setPassword((p) => p || dom);
    }, 300);
    return () => window.clearTimeout(t);
  }, []);

  useEffect(() => {
    try {
      const saved = localStorage.getItem(REMEMBER_EMAIL_KEY);
      if (saved) { setEmail(saved); setRememberMe(true); }
    } catch { /* storage unavailable */ }
  }, []);

  async function handleCredentialSubmit(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    if (/\s/.test(email)) {
      setError('Whitespace is not allowed.');
      return;
    }
    if (/\s/.test(password)) {
      setError('Password cannot contain whitespace characters.');
      return;
    }
    setSubmitting(true);
    try {
      const data = await authApi.login(email, password, rememberMe);
      try {
        if (rememberMe) localStorage.setItem(REMEMBER_EMAIL_KEY, email.trim());
        else localStorage.removeItem(REMEMBER_EMAIL_KEY);
      } catch { /* storage unavailable */ }
      updateLocks(withoutLock(readStoredLocks(), email));
      setAuth(data.token, {
        email: data.email,
        mustChangePassword: data.mustChangePassword,
        role: data.role,
      }, rememberMe);
      setSignedIn(true);
      await new Promise((resolve) => window.setTimeout(resolve, 1300));
      // If a newer build was deployed since this tab loaded, open the next page with the latest code.
      if (await refreshIfStale(data.mustChangePassword ? '/change-password' : '/dashboard')) return;
      if (data.mustChangePassword) {
        // Not `replace: true` — keeps /login in history so the browser back
        // button can return the user to sign-in from the password-setup page.
        navigate('/change-password');
      } else {
        navigate('/dashboard', { replace: true });
      }
    } catch (err) {
      clearAuth();
      if (err instanceof LoginLockedError) {
        updateLocks(withLock(readStoredLocks(), email, err.lockedUntil));
        setError(null);
      } else {
        // A plain "wrong password" means the server no longer has this account locked (unlocked, or reset).
        if (err instanceof LoginRejectedError) updateLocks(withoutLock(readStoredLocks(), email));
        setError(err instanceof Error ? err.message : 'Invalid email or password.');
        emailRef.current?.focus();
      }
    } finally {
      setSubmitting(false);
    }
  }

  const hasError = Boolean(error);

  return (
    <div className="nf-lg">
      {/* Left brand panel — hidden on small screens */}
      <aside className="nf-lg-brand">
        <div className="nf-lg-top">
          <img src={wordmarkUrl} alt="NForce One" className="nf-lg-wordmark" />
          <span className="nf-lg-divider" aria-hidden="true" />
          <span className="nf-lg-product"><BrandName /></span>
        </div>

        <div className="nf-lg-hero">
          <h1 className="nf-lg-headline">
            The modern way to<br />
            manage <em>your workforce.</em>
          </h1>
          <p className="nf-lg-sub">
            Streamline HR processes, empower your people and build a stronger tomorrow, together.
          </p>
        </div>

        <img src="/assets/brand/hero-wave.webp" alt="" aria-hidden="true" className="nf-lg-art" />
        <p className="nf-lg-copy">© {new Date().getFullYear()} NForce One</p>
      </aside>

      {/* Right form panel */}
      <main className="nf-lg-main">
        <div className="nf-lg-card">
          {/* Small screens: the brand sits at the top of the card */}
          <div className="nf-lg-mobile-brand">
            <img src={wordmarkUrl} alt="NForce One" />
            <span><BrandName /></span>
          </div>

          <h2 className="nf-lg-title">Welcome back</h2>
          <p className="nf-lg-lead">Sign in to <BrandName /></p>

          {/* Lock banner */}
          {lockEnd && !hasError && (
            <div role="alert" aria-live="assertive" id={errorId} className="nf-lg-alert">
              <Lock size={15} aria-hidden="true" />
              <span>Your account {email.trim()} has been locked due to multiple incorrect login attempts. {formatRemainingLockTime(lockEnd)} If you've forgotten your password, resetting it unlocks the account.</span>
            </div>
          )}

          {/* Error alert */}
          {hasError && (
            <div role="alert" aria-live="polite" id={errorId} className="nf-lg-alert">
              <AlertCircle size={15} aria-hidden="true" />
              <span>{error}</span>
            </div>
          )}

          {/* Credentials form */}
          <form onSubmit={handleCredentialSubmit} noValidate>
            <div className="nf-lg-field">
              <label htmlFor={emailId} className="nf-lg-label">Email address</label>
              <input
                ref={emailRef}
                id={emailId}
                type="text"
                inputMode="email"
                autoComplete="email"
                placeholder="you@nforceone.com"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                aria-invalid={hasError}
                aria-describedby={(hasError || lockEnd) ? errorId : undefined}
                className={`nf-lg-input${hasError ? ' has-error' : ''}`}
              />
            </div>

            <div className="nf-lg-field">
              <label htmlFor={passId} className="nf-lg-label">Password</label>
              <div className="nf-lg-pw">
                <input
                  ref={passRef}
                  id={passId}
                  type={showPass ? 'text' : 'password'}
                  autoComplete="current-password"
                  placeholder="••••••••••"
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  aria-invalid={hasError}
                  aria-describedby={(hasError || lockEnd) ? errorId : undefined}
                  className={`nf-lg-input${hasError ? ' has-error' : ''}`}
                />
                <button
                  type="button"
                  aria-label={showPass ? 'Hide password' : 'Show password'}
                  onMouseDown={(e) => e.preventDefault()}
                  onClick={() => {
                    // After a refresh the browser can autofill the field without firing onChange, so React's
                    // state is still empty and the re-render on toggle would blank the field. Adopt the DOM value first.
                    const dom = passRef.current?.value ?? '';
                    if (dom !== password) setPassword(dom);
                    setShowPass((v) => !v);
                  }}
                  className="nf-lg-eye"
                >
                  {showPass ? <EyeOff size={17} aria-hidden="true" /> : <Eye size={17} aria-hidden="true" />}
                </button>
              </div>
              <div className="nf-lg-forgot-row">
                  <Link to="/forgot-password" className="nf-lg-forgot">Forgot password?</Link>
                </div>
            </div>

            <label htmlFor={rememberMeId} className="nf-lg-remember">
              <input
                id={rememberMeId}
                type="checkbox"
                checked={rememberMe}
                onChange={(e) => setRememberMe(e.target.checked)}
              />
              <span>Remember me</span>
            </label>

            <div className="nf-lg-btnwrap">
            <button type="submit" className={`nf-lg-submit${signedIn ? ' is-done' : ''}`} disabled={submitting || signedIn}>
              {signedIn ? (
                <>
                  <svg className="nf-lg-tick" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="3" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <circle className="nf-lg-tick-ring" cx="12" cy="12" r="10" />
                    <path className="nf-lg-tick-mark" d="M7 12.5l3.2 3.2L17 9" />
                  </svg>
                  Signed in
                </>
              ) : submitting ? (
                <>
                  <span className="nf-lg-spin" aria-hidden="true" />
                  Signing in…
                </>
              ) : (
                <>Sign in <ArrowRight size={16} aria-hidden="true" /></>
              )}
            </button>
            {signedIn && <SignInConfetti />}
            </div>
          </form>

          <div className="nf-lg-help">
            <b>Need help signing in?</b>
            <span>Contact your HR team for account support.</span>
          </div>
        </div>
      </main>
    </div>
  );
}
