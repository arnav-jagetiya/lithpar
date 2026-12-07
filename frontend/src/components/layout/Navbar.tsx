import React, { useState, useEffect, useRef } from 'react';
import { Link } from 'react-router-dom';
import { useAuth } from '../../context/AuthContext';
import { ArrowRight, Sparkles, Menu, X, LogIn } from 'lucide-react';
import { Button } from '../common/Button';
import { ThemeTray } from '../common/ThemeTray';
import { LithparLogo } from '../common/LithparLogo';

export const Navbar: React.FC = () => {
  const { isAuthenticated } = useAuth();
  const [isMobileMenuOpen, setIsMobileMenuOpen] = useState(false);
  const mobileMenuRef = useRef<HTMLDivElement>(null);
  const menuButtonRef = useRef<HTMLButtonElement>(null);

  // Close mobile drawer on Escape key and manage focus
  useEffect(() => {
    const handleKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && isMobileMenuOpen) {
        setIsMobileMenuOpen(false);
        menuButtonRef.current?.focus();
      }
    };

    if (isMobileMenuOpen) {
      document.addEventListener('keydown', handleKeyDown);
      document.body.style.overflow = 'hidden';
    } else {
      document.body.style.overflow = '';
    }

    return () => {
      document.removeEventListener('keydown', handleKeyDown);
      document.body.style.overflow = '';
    };
  }, [isMobileMenuOpen]);

  const navLinks = [
    { label: 'Spatial Twin', href: '#spatial-warehouse' },
    { label: 'Capabilities', href: '#capabilities' },
    { label: 'Storytelling Lab', href: '#storytelling' },
    { label: 'Zero-Drift', href: '#integrity' },
    { label: 'Architecture', href: '#architecture' },
  ];

  return (
    <nav className="fixed top-0 left-0 right-0 z-40 bg-[var(--bg-surface)]/90 backdrop-blur-md border-b border-[var(--border-default)] transition-colors">
      <div className="max-w-7xl mx-auto px-4 sm:px-6 h-16 flex items-center justify-between gap-4">
        {/* Brand */}
        <Link to="/" className="flex items-center shrink-0 group" aria-label="LITHPAR Home">
          <LithparLogo badge="LIVING WAREHOUSE" />
        </Link>

        {/* Desktop Anchor Navigation — spaced, uncrowded, non-wrapping */}
        <div className="hidden lg:flex items-center gap-6 xl:gap-8 text-xs font-semibold text-[var(--text-secondary)]">
          {navLinks.map((link) => (
            <a
              key={link.href}
              href={link.href}
              className="hover:text-[var(--signal-primary)] transition-colors whitespace-nowrap"
            >
              {link.label}
            </a>
          ))}
        </div>

        {/* CTA & Theme Controls */}
        <div className="flex items-center gap-2 sm:gap-3">
          <ThemeTray />

          {isAuthenticated ? (
            <Link to="/app/dashboard">
              <Button size="sm" icon={<ArrowRight className="w-3.5 h-3.5" />}>
                Operations Console
              </Button>
            </Link>
          ) : (
            <div className="flex items-center gap-2">
              <Link to="/login?demo=true">
                <Button
                  size="sm"
                  variant="primary"
                  icon={<Sparkles className="w-3.5 h-3.5" />}
                  className="whitespace-nowrap font-bold"
                >
                  <span className="hidden xs:inline">Explore Live</span> Demo
                </Button>
              </Link>
              <Link to="/login" className="hidden sm:inline-flex">
                <Button size="sm" variant="ghost" icon={<LogIn className="w-3.5 h-3.5" />}>
                  Sign In
                </Button>
              </Link>
            </div>
          )}

          {/* Mobile Navigation Toggle Button */}
          <button
            ref={menuButtonRef}
            onClick={() => setIsMobileMenuOpen(!isMobileMenuOpen)}
            className="lg:hidden p-2 rounded-lg text-[var(--text-secondary)] hover:text-[var(--text-primary)] hover:bg-[var(--bg-raised)] transition-colors"
            aria-expanded={isMobileMenuOpen}
            aria-label={isMobileMenuOpen ? 'Close navigation menu' : 'Open navigation menu'}
          >
            {isMobileMenuOpen ? <X className="w-5 h-5" /> : <Menu className="w-5 h-5" />}
          </button>
        </div>
      </div>

      {/* Mobile Navigation Drawer */}
      {isMobileMenuOpen && (
        <div
          ref={mobileMenuRef}
          role="dialog"
          aria-modal="true"
          aria-label="Mobile Navigation"
          className="lg:hidden fixed inset-x-0 top-16 bg-[var(--bg-surface)]/95 backdrop-blur-xl border-b border-[var(--border-default)] px-6 py-6 shadow-2xl transition-all"
        >
          <div className="flex flex-col space-y-4">
            <span className="text-[10px] font-mono uppercase tracking-wider text-[var(--text-muted)] font-semibold">
              Platform Navigation
            </span>
            <div className="flex flex-col space-y-2">
              {navLinks.map((link) => (
                <a
                  key={link.href}
                  href={link.href}
                  onClick={() => setIsMobileMenuOpen(false)}
                  className="px-3 py-2 rounded-lg text-sm font-semibold text-[var(--text-primary)] hover:bg-[var(--bg-raised)] transition-colors"
                >
                  {link.label}
                </a>
              ))}
            </div>

            <div className="pt-4 border-t border-[var(--border-default)] flex flex-col gap-2.5">
              {isAuthenticated ? (
                <Link to="/app/dashboard" onClick={() => setIsMobileMenuOpen(false)}>
                  <Button className="w-full" size="md" icon={<ArrowRight className="w-4 h-4" />}>
                    Operations Console
                  </Button>
                </Link>
              ) : (
                <>
                  <Link to="/login?demo=true" onClick={() => setIsMobileMenuOpen(false)}>
                    <Button className="w-full" size="md" variant="primary" icon={<Sparkles className="w-4 h-4" />}>
                      Explore Live Demo (Acme Industrial)
                    </Button>
                  </Link>
                  <Link to="/login" onClick={() => setIsMobileMenuOpen(false)}>
                    <Button className="w-full" size="md" variant="outline" icon={<LogIn className="w-4 h-4" />}>
                      Sign In to Account
                    </Button>
                  </Link>
                </>
              )}
            </div>
          </div>
        </div>
      )}
    </nav>
  );
};
