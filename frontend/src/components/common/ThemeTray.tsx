import React, { useState, useRef, useEffect, useId } from 'react';
import { Sun, Moon, Monitor, Check, ChevronDown } from 'lucide-react';
import { useTheme, type ThemeMode } from '../../context/ThemeContext';

interface ThemeOption {
  mode: ThemeMode;
  label: string;
  description: string;
  icon: React.ReactNode;
  iconBg: string;
}

const TABBABLE_SELECTOR = [
  'a[href]',
  'button:not([disabled])',
  'input:not([disabled]):not([type="hidden"])',
  'select:not([disabled])',
  'textarea:not([disabled])',
  'summary',
  '[tabindex]:not([tabindex="-1"])',
].join(',');

function isTabbableElement(element: HTMLElement, scopeRoot: HTMLElement): boolean {
  if (element.tabIndex < 0 || element.matches(':disabled')) return false;
  if (window.getComputedStyle(element).visibility === 'hidden') return false;

  let current: HTMLElement | null = element;
  while (current) {
    if (
      current.hasAttribute('hidden') ||
      current.hasAttribute('inert') ||
      current.getAttribute('aria-hidden') === 'true'
    ) {
      return false;
    }
    if (window.getComputedStyle(current).display === 'none') {
      return false;
    }
    if (current === scopeRoot) break;
    current = current.parentElement;
  }
  return true;
}

function getAdjacentTabStop(
  trigger: HTMLButtonElement,
  trayContainer: HTMLElement | null,
  direction: 1 | -1
): HTMLElement | null {
  const dialog = trigger.closest<HTMLElement>('[role="dialog"][aria-modal="true"]');
  const scopeRoot = dialog ?? document.body;
  const candidates = Array.from(scopeRoot.querySelectorAll<HTMLElement>(TABBABLE_SELECTOR))
    .filter((element) => {
      if (element !== trigger && trayContainer && trayContainer.contains(element)) {
        return false;
      }
      return isTabbableElement(element, scopeRoot);
    });

  const positive = candidates.filter((el) => el.tabIndex > 0).sort((a, b) => a.tabIndex - b.tabIndex);
  const natural = candidates.filter((el) => el.tabIndex === 0);
  const ordered = [...positive, ...natural];

  const triggerIdx = ordered.indexOf(trigger);
  if (triggerIdx < 0) return null;

  const targetIdx = triggerIdx + direction;
  if (targetIdx >= 0 && targetIdx < ordered.length) {
    return ordered[targetIdx];
  }
  if (dialog && ordered.length > 0) {
    return ordered[(targetIdx + ordered.length) % ordered.length];
  }
  return null;
}

export const ThemeTray: React.FC<{ className?: string }> = ({ className = '' }) => {
  const { theme, resolvedTheme, setTheme } = useTheme();
  const [isOpen, setIsOpen] = useState(false);
  const [activeIndex, setActiveIndex] = useState(0);
  const containerRef = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const optionRefs = useRef<Array<HTMLButtonElement | null>>([]);
  const typeaheadBufferRef = useRef('');
  const typeaheadTimerRef = useRef<number | null>(null);
  const menuId = useId();
  const menuLabelId = useId();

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

  const selectedIndex = Math.max(0, options.findIndex((option) => option.mode === theme));

  const clearTypeahead = () => {
    typeaheadBufferRef.current = '';
    if (typeaheadTimerRef.current !== null) {
      window.clearTimeout(typeaheadTimerRef.current);
      typeaheadTimerRef.current = null;
    }
  };

  const openMenu = (index = selectedIndex) => {
    clearTypeahead();
    setActiveIndex(index);
    setIsOpen(true);
  };

  const closeMenu = (restoreFocus = true) => {
    clearTypeahead();
    if (restoreFocus) triggerRef.current?.focus();
    setIsOpen(false);
  };

  const selectOption = (option: ThemeOption) => {
    setTheme(option.mode);
    closeMenu(true);
  };

  useEffect(() => {
    return () => clearTypeahead();
  }, []);

  useEffect(() => {
    const handleOutsideClick = (event: MouseEvent) => {
      if (containerRef.current && !containerRef.current.contains(event.target as Node)) {
        clearTypeahead();
        setIsOpen(false);
      }
    };
    if (isOpen) document.addEventListener('mousedown', handleOutsideClick);
    return () => document.removeEventListener('mousedown', handleOutsideClick);
  }, [isOpen]);

  useEffect(() => {
    if (isOpen) optionRefs.current[activeIndex]?.focus();
  }, [activeIndex, isOpen]);

  const handleTriggerKeyDown = (event: React.KeyboardEvent<HTMLButtonElement>) => {
    if (event.key === 'ArrowDown') {
      event.preventDefault();
      openMenu(selectedIndex);
    } else if (event.key === 'ArrowUp') {
      event.preventDefault();
      openMenu(options.length - 1);
    }
  };

  const findTypeaheadMatch = (search: string): number => {
    const startIndex = search.length === 1 ? (activeIndex + 1) % options.length : activeIndex;
    for (let offset = 0; offset < options.length; offset += 1) {
      const candidateIndex = (startIndex + offset) % options.length;
      if (options[candidateIndex].label.toLocaleLowerCase().startsWith(search)) {
        return candidateIndex;
      }
    }
    return -1;
  };

  const handleMenuKeyDown = (event: React.KeyboardEvent<HTMLDivElement>) => {
    let nextIndex: number | undefined;
    if (event.key === 'ArrowDown') nextIndex = (activeIndex + 1) % options.length;
    if (event.key === 'ArrowUp') nextIndex = (activeIndex - 1 + options.length) % options.length;
    if (event.key === 'Home') nextIndex = 0;
    if (event.key === 'End') nextIndex = options.length - 1;

    if (nextIndex !== undefined) {
      event.preventDefault();
      clearTypeahead();
      setActiveIndex(nextIndex);
      return;
    }
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      closeMenu(true);
    } else if (event.key === 'Tab') {
      const direction: 1 | -1 = event.shiftKey ? -1 : 1;
      const trigger = triggerRef.current;
      const nextStop = trigger
        ? getAdjacentTabStop(trigger, containerRef.current, direction)
        : null;

      if (nextStop) {
        event.preventDefault();
        closeMenu(false);
        nextStop.focus();
      } else {
        closeMenu(true);
      }
    } else if (
      event.key.length === 1 &&
      /\S/.test(event.key) &&
      !event.ctrlKey &&
      !event.metaKey &&
      !event.altKey
    ) {
      const char = event.key.toLocaleLowerCase();
      const nextBuffer = typeaheadBufferRef.current + char;
      let matchingIndex = findTypeaheadMatch(nextBuffer);

      if (matchingIndex < 0) {
        matchingIndex = findTypeaheadMatch(char);
        typeaheadBufferRef.current = char;
      } else {
        typeaheadBufferRef.current = nextBuffer;
      }

      if (typeaheadTimerRef.current !== null) {
        window.clearTimeout(typeaheadTimerRef.current);
      }
      typeaheadTimerRef.current = window.setTimeout(() => {
        typeaheadBufferRef.current = '';
        typeaheadTimerRef.current = null;
      }, 500);

      if (matchingIndex >= 0) {
        event.preventDefault();
        setActiveIndex(matchingIndex);
      }
    }
  };

  const currentOption = options[selectedIndex];
  const activeIcon = theme === 'system'
    ? (resolvedTheme === 'dark' ? <Moon className="w-3.5 h-3.5 text-[#C6F36B]" /> : <Sun className="w-3.5 h-3.5 text-[#385916]" />)
    : currentOption.icon;

  return (
    <div className={`relative inline-block text-left ${className}`} ref={containerRef}>
      <button
        ref={triggerRef}
        type="button"
        data-testid="theme-tray-trigger"
        onClick={() => (isOpen ? closeMenu(true) : openMenu())}
        onKeyDown={handleTriggerKeyDown}
        aria-haspopup="menu"
        aria-controls={isOpen ? menuId : undefined}
        aria-expanded={isOpen}
        aria-label={`Theme mode: currently ${theme}. Activate to change.`}
        className="inline-flex items-center gap-2 px-2.5 py-1.5 rounded-lg text-xs font-medium text-[var(--text-primary)] bg-[var(--bg-surface)] border border-[var(--border-default)] hover:bg-[var(--bg-card-hover)] shadow-xs focus:outline-none focus:ring-2 focus:ring-[var(--border-accent)] transition-all cursor-pointer"
      >
        <span className="flex items-center justify-center w-5 h-5 rounded-md bg-[var(--bg-raised)]">
          {activeIcon}
        </span>
        <span className="hidden sm:inline font-medium capitalize">{theme}</span>
        <ChevronDown
          className={`w-3.5 h-3.5 text-[var(--text-muted)] transition-transform duration-200 ${isOpen ? 'rotate-180' : ''}`}
        />
      </button>

      {isOpen && (
        <div
          className="absolute right-0 mt-2 w-80 rounded-xl bg-[var(--bg-surface)]/95 backdrop-blur-md border border-[var(--border-default)] shadow-2xl p-2 z-50 animate-in fade-in zoom-in-95 duration-150 origin-top-right text-[var(--text-primary)]"
        >
          <div className="px-3 py-2 border-b border-[var(--border-default)] mb-1.5">
            <p
              id={menuLabelId}
              className="text-[11px] font-semibold tracking-wider text-[var(--text-secondary)] uppercase font-mono"
            >
              Mineral & Signal Appearance
            </p>
            <p className="text-xs text-[var(--text-muted)] mt-0.5">
              Select calibrated aesthetic or synchronize with OS
            </p>
          </div>

          <div
            id={menuId}
            role="menu"
            aria-orientation="vertical"
            aria-labelledby={menuLabelId}
            onKeyDown={handleMenuKeyDown}
            className="space-y-1 focus:outline-none"
          >
            {options.map((option, index) => {
              const isSelected = theme === option.mode;
              return (
                <button
                  ref={(element) => { optionRefs.current[index] = element; }}
                  key={option.mode}
                  type="button"
                  role="menuitemradio"
                  aria-checked={isSelected}
                  tabIndex={index === activeIndex ? 0 : -1}
                  data-theme-mode={option.mode}
                  onFocus={() => setActiveIndex(index)}
                  onClick={() => selectOption(option)}
                  className={`w-full flex items-start gap-3 p-2.5 rounded-lg text-left transition-all cursor-pointer focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--border-accent)] ${
                    isSelected
                      ? 'bg-[var(--bg-raised)] dark:bg-[var(--signal-primary-tint)] border border-[var(--signal-primary-border)]'
                      : 'hover:bg-[var(--bg-card-hover)] border border-transparent'
                  }`}
                >
                  <div className={`flex items-center justify-center w-8 h-8 rounded-lg shrink-0 ${option.iconBg}`}>
                    {option.icon}
                  </div>
                  <div className="flex-1 min-w-0">
                    <div className="flex items-center justify-between">
                      <span className={`text-xs font-semibold ${isSelected ? 'text-[var(--signal-primary)]' : 'text-[var(--text-primary)]'}`}>
                        {option.label}
                      </span>
                      {isSelected && <Check className="w-4 h-4 text-[var(--signal-primary)] shrink-0" />}
                    </div>
                    <p className="text-[11px] text-[var(--text-secondary)] mt-0.5 leading-snug">
                      {option.description}
                    </p>
                  </div>
                </button>
              );
            })}
          </div>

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
