import React, { useState, useRef, useEffect } from 'react';
import { Sun, Moon, Monitor, Check, ChevronDown } from 'lucide-react';
import { useTheme, type ThemeMode } from '../../context/ThemeContext';

interface ThemeOption {
  mode: ThemeMode;
  label: string;
  description: string;
  icon: React.ReactNode;
  iconBg: string;
}

export const ThemeTray: React.FC<{ className?: string }> = ({ className = '' }) => {
  const { theme, resolvedTheme, setTheme } = useTheme();
  const [isOpen, setIsOpen] = useState(false);
  const containerRef = useRef<HTMLDivElement>(null);

  const options: ThemeOption[] = [
    {
      mode: 'light',
      label: 'Warm Mineral (Light)',
      description: 'Porcelain & limestone with Signal Green clarity',
      icon: <Sun className="w-4 h-4 text-[#385916]" />,
      iconBg: 'bg-[#E9EEE6] text-[#385916]',
    },
    {
      mode: 'dark',
      label: 'Midnight Mineral (Dark)',
      description: 'Carbon & deep pine with Signal Lime precision',
      icon: <Moon className="w-4 h-4 text-[#C6F36B]" />,
      iconBg: 'bg-[#1B2922] text-[#C6F36B]',
    },
    {
      mode: 'system',
      label: 'System Preference',
      description: 'Synchronizes dynamically with operating system',
      icon: <Monitor className="w-4 h-4 text-[var(--signal-accent)]" />,
      iconBg: 'bg-[var(--bg-elevated)] text-[var(--signal-accent)]',
    },
  ];

  // Close on outside click
  useEffect(() => {
    const handleOutsideClick = (event: MouseEvent) => {
      if (containerRef.current && !containerRef.current.contains(event.target as Node)) {
        setIsOpen(false);
      }
    };
    if (isOpen) {
      document.addEventListener('mousedown', handleOutsideClick);
    }
    return () => document.removeEventListener('mousedown', handleOutsideClick);
  }, [isOpen]);

  // Close on Escape key
  useEffect(() => {
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && isOpen) {
        setIsOpen(false);
      }
    };
    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, [isOpen]);

  const currentOption = options.find((opt) => opt.mode === theme) || options[2];
  const activeIcon = theme === 'system'
    ? (resolvedTheme === 'dark' ? <Moon className="w-3.5 h-3.5 text-[#C6F36B]" /> : <Sun className="w-3.5 h-3.5 text-[#385916]" />)
    : currentOption.icon;

  return (
    <div className={`relative inline-block text-left ${className}`} ref={containerRef}>
      {/* Trigger Button */}
      <button
        type="button"
        data-testid="theme-tray-trigger"
        onClick={() => setIsOpen((prev) => !prev)}
        aria-haspopup="true"
        aria-expanded={isOpen}
        aria-label={`Theme mode: currently ${theme}. Click to change.`}
        className="inline-flex items-center gap-2 px-2.5 py-1.5 rounded-lg text-xs font-medium text-[var(--text-primary)] bg-[var(--bg-surface)] border border-[var(--border-default)] hover:bg-[var(--bg-card-hover)] shadow-xs focus:outline-none focus:ring-2 focus:ring-[var(--border-accent)] transition-all cursor-pointer"
      >
        <span className="flex items-center justify-center w-5 h-5 rounded-md bg-[var(--bg-raised)]">
          {activeIcon}
        </span>
        <span className="hidden sm:inline font-medium capitalize">{theme}</span>
        <ChevronDown
          className={`w-3.5 h-3.5 text-[var(--text-muted)] transition-transform duration-200 ${
            isOpen ? 'rotate-180' : ''
          }`}
        />
      </button>

      {/* Popover Menu Tray */}
      {isOpen && (
        <div
          role="menu"
          aria-orientation="vertical"
          aria-label="Appearance options"
          className="absolute right-0 mt-2 w-80 rounded-xl bg-[var(--bg-surface)]/95 backdrop-blur-md border border-[var(--border-default)] shadow-2xl p-2 z-50 focus:outline-none animate-in fade-in zoom-in-95 duration-150 origin-top-right text-[var(--text-primary)]"
        >
          {/* Header */}
          <div className="px-3 py-2 border-b border-[var(--border-default)] mb-1.5">
            <p className="text-[11px] font-semibold tracking-wider text-[var(--text-secondary)] uppercase font-mono">
              Mineral & Signal Appearance
            </p>
            <p className="text-xs text-[var(--text-muted)] mt-0.5">
              Select calibrated aesthetic or synchronize with OS
            </p>
          </div>

          {/* Options */}
          <div className="space-y-1">
            {options.map((option) => {
              const isSelected = theme === option.mode;
              return (
                <button
                  key={option.mode}
                  type="button"
                  role="menuitem"
                  data-theme-mode={option.mode}
                  onClick={() => {
                    setTheme(option.mode);
                    setIsOpen(false);
                  }}
                  className={`w-full flex items-start gap-3 p-2.5 rounded-lg text-left transition-all cursor-pointer ${
                    isSelected
                      ? 'bg-[var(--bg-raised)] dark:bg-[var(--signal-primary-tint)] border border-[var(--signal-primary-border)]'
                      : 'hover:bg-[var(--bg-card-hover)] border border-transparent'
                  }`}
                >
                  <div
                    className={`flex items-center justify-center w-8 h-8 rounded-lg shrink-0 ${option.iconBg}`}
                  >
                    {option.icon}
                  </div>
                  <div className="flex-1 min-w-0">
                    <div className="flex items-center justify-between">
                      <span
                        className={`text-xs font-semibold ${
                          isSelected
                            ? 'text-[var(--signal-primary)]'
                            : 'text-[var(--text-primary)]'
                        }`}
                      >
                        {option.label}
                      </span>
                      {isSelected && (
                        <Check className="w-4 h-4 text-[var(--signal-primary)] shrink-0" />
                      )}
                    </div>
                    <p className="text-[11px] text-[var(--text-secondary)] mt-0.5 leading-snug">
                      {option.description}
                    </p>
                  </div>
                </button>
              );
            })}
          </div>

          {/* Active status footer */}
          <div className="mt-2 pt-2 px-2.5 pb-1 border-t border-[var(--border-default)] flex items-center justify-between text-[11px] text-[var(--text-muted)]">
            <span>Active palette:</span>
            <span className="font-mono text-[var(--signal-primary)] font-semibold capitalize">
              {resolvedTheme === 'dark' ? 'Midnight Mineral' : 'Warm Mineral'}
            </span>
          </div>
        </div>
      )}
    </div>
  );
};
