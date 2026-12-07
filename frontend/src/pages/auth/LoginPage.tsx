import React, { useState, useEffect, useCallback } from 'react';
import { useNavigate, Link, useSearchParams } from 'react-router-dom';
import { useAuth } from '../../context/AuthContext';
import { isAbortError } from '../../api/client';
import { Button } from '../../components/common/Button';
import { Input } from '../../components/common/Input';
import { ThemeTray } from '../../components/common/ThemeTray';
import { LithparMark } from '../../components/common/LithparLogo';
import {
  Lock,
  Mail,
  AlertCircle,
  Eye,
  EyeOff,
  Sparkles,
  ArrowRight,
  UserPlus,
} from 'lucide-react';

const SAVED_EMAIL_KEY = 'stockguard_saved_email';

export const LoginPage: React.FC = () => {
  const [searchParams] = useSearchParams();
  const [email, setEmail] = useState(() => {
    if (typeof window === 'undefined') return '';
    return localStorage.getItem(SAVED_EMAIL_KEY) || '';
  });
  const [password, setPassword] = useState('');
  const [rememberEmail, setRememberEmail] = useState(() => {
    if (typeof window === 'undefined') return false;
    return !!localStorage.getItem(SAVED_EMAIL_KEY);
  });
  const [showPassword, setShowPassword] = useState(false);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [isLoading, setIsLoading] = useState(false);
  const [isDemoVisitorLoading, setIsDemoVisitorLoading] = useState(
    () => searchParams.get('demo') === 'true'
  );

  const { login, loginDemoVisitor } = useAuth();
  const navigate = useNavigate();

  const handleDemoVisitorLogin = useCallback(async () => {
    setErrorMessage(null);
    setIsDemoVisitorLoading(true);
    try {
      await loginDemoVisitor();
      navigate('/app/dashboard');
    } catch (err: unknown) {
      if (err instanceof Error) {
        setErrorMessage(err.message);
      } else {
        setErrorMessage('Failed to establish public demo session.');
      }
    } finally {
      setIsDemoVisitorLoading(false);
    }
  }, [loginDemoVisitor, navigate]);

  // Auto-login if demo=true query parameter is present on mount
  useEffect(() => {
    if (searchParams.get('demo') !== 'true') return;

    const controller = new AbortController();
    loginDemoVisitor(controller.signal)
      .then(() => {
        if (!controller.signal.aborted) {
          navigate('/app/dashboard');
        }
      })
      .catch((err: unknown) => {
        if (isAbortError(err)) return;
        if (!controller.signal.aborted) {
          setIsDemoVisitorLoading(false);
          setErrorMessage(
            err instanceof Error ? err.message : 'Failed to establish public demo session.'
          );
        }
      });

    return () => {
      controller.abort();
    };
  }, [searchParams, loginDemoVisitor, navigate]);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!email.trim() || !password) {
      setErrorMessage('Please enter both email and password.');
      return;
    }

    setErrorMessage(null);
    setIsLoading(true);

    try {
      if (rememberEmail) {
        localStorage.setItem(SAVED_EMAIL_KEY, email.trim());
      } else {
        localStorage.removeItem(SAVED_EMAIL_KEY);
      }

      await login(email.trim(), password);
      navigate('/app/dashboard');
    } catch (err: unknown) {
      if (err instanceof Error) {
        setErrorMessage(err.message);
      } else {
        setErrorMessage('Authentication failed. Please check your credentials and retry.');
      }
    } finally {
      setIsLoading(false);
    }
  };

  return (
    <div className="min-h-screen bg-[var(--bg-canvas)] flex flex-col justify-center items-center px-4 py-12 relative overflow-hidden transition-colors">
      {/* Top Controls: Return to Home & Theme Tray */}
      <div className="absolute top-6 left-6 right-6 flex items-center justify-between z-20">
        <Link
          to="/"
          className="text-xs font-medium text-[var(--text-secondary)] hover:text-[var(--text-primary)] transition-colors flex items-center gap-1.5"
        >
          &larr; Back to Platform Overview
        </Link>
        <ThemeTray />
      </div>

      {/* Background Radial Glow */}
      <div className="absolute top-1/2 left-1/2 -translate-x-1/2 -translate-y-1/2 w-[550px] h-[550px] bg-gradient-to-tr from-[#C6F36B]/10 via-[#116A59]/5 to-transparent rounded-full blur-3xl pointer-events-none -z-10" />

      {/* Brand Header */}
      <div className="sm:mx-auto sm:w-full sm:max-w-md text-center mb-6">
        <div className="inline-flex items-center justify-center mb-3">
          <LithparMark className="w-12 h-12 rounded-2xl shadow-xl ring-4 ring-[var(--signal-primary-tint)]" />
        </div>
        <h2 className="text-2xl font-extrabold tracking-tight text-[var(--text-primary)]">
          Sign In to LITHPAR
        </h2>
        <p className="mt-1.5 text-xs text-[var(--text-secondary)] max-w-xs mx-auto">
          Every movement. Accounted for. — Enterprise inventory integrity &amp; double-entry ledger console.
        </p>
      </div>

      {/* Authentication Card */}
      <div className="sm:mx-auto sm:w-full sm:max-w-md">
        <div className="bg-[var(--bg-surface)]/95 backdrop-blur-xl py-8 px-6 sm:px-9 shadow-2xl rounded-2xl border border-[var(--border-default)] space-y-5">
          {errorMessage && (
            <div
              data-testid="login-error"
              className="p-3.5 rounded-xl bg-[var(--signal-crimson-tint)] border border-[var(--signal-crimson-border)] flex items-start gap-2.5 text-xs text-[var(--signal-crimson)] animate-in fade-in"
            >
              <AlertCircle className="w-4 h-4 shrink-0 mt-0.5 text-[var(--signal-crimson)]" />
              <span>{errorMessage}</span>
            </div>
          )}

          {/* Public Demonstration Card */}
          <div className="p-4 rounded-xl bg-gradient-to-br from-[#385916]/10 via-[#116A59]/05 to-[#385916]/10 dark:from-[#C6F36B]/15 dark:via-[#6CD8C0]/08 dark:to-[#C6F36B]/05 border border-[var(--signal-primary-border)] space-y-2.5">
            <div className="flex items-center justify-between">
              <span className="text-xs font-bold text-[var(--text-primary)] flex items-center gap-1.5">
                <Sparkles className="w-4 h-4 text-[var(--signal-primary)]" />
                Public Demonstration
              </span>
              <span className="text-[10px] font-mono px-2 py-0.5 rounded bg-[var(--signal-primary-tint)] text-[var(--signal-primary)] font-bold border border-[var(--signal-primary-border)]">
                READ-ONLY
              </span>
            </div>
            <p className="text-[11px] text-[var(--text-secondary)] leading-relaxed">
              Explore Acme Industrial Supply Pvt. Ltd. with real inventory balances, 3 facilities, active orders, and immutable audit logs. No credentials required.
            </p>
            <Button
              type="button"
              variant="outline"
              size="sm"
              className="w-full border-[var(--signal-primary-border)] text-[var(--signal-primary)] hover:bg-[var(--bg-raised)] dark:hover:bg-[var(--signal-primary-tint)] font-semibold flex items-center justify-center gap-2 cursor-pointer shadow-xs"
              onClick={handleDemoVisitorLogin}
              isLoading={isDemoVisitorLoading}
            >
              <span>Explore as Demo Visitor</span>
              <ArrowRight className="w-3.5 h-3.5" />
            </Button>
          </div>

          <div className="relative flex items-center justify-center">
            <div className="border-t border-[var(--border-default)] w-full" />
            <span className="bg-[var(--bg-surface)] px-2 text-[10px] text-[var(--text-muted)] font-mono uppercase tracking-wider shrink-0">
              Or sign in with account
            </span>
            <div className="border-t border-[var(--border-default)] w-full" />
          </div>

          <form onSubmit={handleSubmit} className="space-y-4">
            <div>
              <Input
                label="Work Email Address"
                type="email"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="name@company.com"
                icon={<Mail className="w-4 h-4 text-[var(--text-muted)]" />}
                autoComplete="email"
              />
            </div>

            <div>
              <Input
                label="Account Password"
                type={showPassword ? 'text' : 'password'}
                required
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="••••••••••••"
                icon={<Lock className="w-4 h-4 text-[var(--text-muted)]" />}
                autoComplete="current-password"
                rightElement={
                  <button
                    type="button"
                    onClick={() => setShowPassword(!showPassword)}
                    className="text-[var(--text-muted)] hover:text-[var(--text-primary)] focus:outline-none transition-colors cursor-pointer"
                    title={showPassword ? 'Hide password' : 'Show password'}
                    aria-label={showPassword ? 'Hide password' : 'Show password'}
                  >
                    {showPassword ? (
                      <EyeOff className="w-4 h-4" />
                    ) : (
                      <Eye className="w-4 h-4" />
                    )}
                  </button>
                }
              />
            </div>

            {/* Remember Email Checkbox */}
            <div className="flex items-center justify-between text-xs">
              <label className="flex items-center gap-2 cursor-pointer text-[var(--text-secondary)] select-none">
                <input
                  type="checkbox"
                  checked={rememberEmail}
                  onChange={(e) => setRememberEmail(e.target.checked)}
                  className="rounded border-[var(--border-default)] text-[var(--signal-primary)] focus:ring-[var(--signal-primary-tint)] w-3.5 h-3.5"
                />
                <span>Remember work email</span>
              </label>
            </div>

            <Button
              type="submit"
              variant="primary"
              className="w-full mt-2 cursor-pointer flex items-center justify-center gap-2"
              isLoading={isLoading}
            >
              <span>Sign In to Console</span>
              <ArrowRight className="w-4 h-4" />
            </Button>
          </form>

          {/* Create Account Link */}
          <div className="pt-4 border-t border-[var(--border-default)] flex flex-col items-center gap-3">
            <div className="text-xs text-[var(--text-secondary)] flex items-center justify-center gap-1.5">
              <span>Need a new organization tenant?</span>
              <Link
                to="/register"
                className="font-semibold text-[var(--signal-primary)] hover:underline flex items-center gap-1 cursor-pointer"
              >
                <UserPlus className="w-3.5 h-3.5" />
                <span>Create Account</span>
              </Link>
            </div>
          </div>
        </div>
      </div>

      <p className="mt-6 text-[11px] text-[var(--text-secondary)] text-center font-mono">
        Secured with BCrypt · HttpOnly Refresh Cookies · CSRF Validation · Tenant Isolation
      </p>
    </div>
  );
};
