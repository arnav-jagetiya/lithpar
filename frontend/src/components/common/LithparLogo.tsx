import React from 'react';

interface LithparMarkProps {
  className?: string;
  variant?: 'tile' | 'bare';
}

/**
 * LITHPAR Cleaved Monolith emblem ("Strata Monolith" — Direction 1).
 * Two 180-degree congruent mineral strata slabs separated by a calibrated cleavage seam.
 */
export const LithparMark: React.FC<LithparMarkProps> = ({
  className = 'w-8 h-8',
  variant = 'tile',
}) => {
  if (variant === 'bare') {
    return (
      <svg
        viewBox="0 0 32 32"
        fill="none"
        xmlns="http://www.w3.org/2000/svg"
        className={className}
        aria-hidden="true"
      >
        <path
          d="M16 3L27 9.5V11.4L19.5 14.4L18.2 13H13.8L12.5 14.8L5 17.8V9.5L16 3Z"
          className="fill-[var(--text-primary)]"
        />
        <path
          d="M16 29L5 22.5V20.6L12.5 17.6L13.8 19H18.2L19.5 17.2L27 14.2V22.5L16 29Z"
          className="fill-[var(--signal-accent)]"
        />
        <rect
          x="14.4"
          y="14.4"
          width="3.2"
          height="3.2"
          rx="0.6"
          className="fill-[var(--signal-primary)]"
        />
      </svg>
    );
  }

  return (
    <div
      className={`rounded-lg bg-[var(--bg-subtle)] dark:bg-[#0B100F] border border-[var(--border-default)] dark:border-[#26362E] flex items-center justify-center shrink-0 shadow-xs transition-colors ${className}`}
      aria-hidden="true"
    >
      <svg
        viewBox="0 0 32 32"
        fill="none"
        xmlns="http://www.w3.org/2000/svg"
        className="w-[74%] h-[74%]"
      >
        <path
          d="M16 3L27 9.5V11.4L19.5 14.4L18.2 13H13.8L12.5 14.8L5 17.8V9.5L16 3Z"
          className="fill-[var(--text-primary)] dark:fill-[#EEF3EA]"
        />
        <path
          d="M16 29L5 22.5V20.6L12.5 17.6L13.8 19H18.2L19.5 17.2L27 14.2V22.5L16 29Z"
          className="fill-[var(--signal-accent)] dark:fill-[#6CD8C0]"
        />
        <rect
          x="14.4"
          y="14.4"
          width="3.2"
          height="3.2"
          rx="0.6"
          className="fill-[var(--signal-primary)] dark:fill-[#C6F36B]"
        />
      </svg>
    </div>
  );
};

interface LithparLogoProps {
  badge?: string;
  subtitle?: string;
  markClassName?: string;
  wordmarkClassName?: string;
}

export const LithparLogo: React.FC<LithparLogoProps> = ({
  badge,
  subtitle,
  markClassName = 'w-8 h-8',
  wordmarkClassName = 'text-sm',
}) => {
  return (
    <div className="flex items-center gap-2.5 shrink-0">
      <LithparMark className={markClassName} />
      <div className="flex flex-col">
        <div className="flex items-center gap-2">
          <span
            className={`font-display font-bold tracking-[0.08em] text-[var(--text-primary)] leading-none ${wordmarkClassName}`}
          >
            LITHPAR
          </span>
          {badge && (
            <span className="hidden sm:inline-block text-[9px] font-mono px-1.5 py-0.5 rounded bg-[var(--bg-raised)] dark:bg-[var(--signal-primary-tint)] text-[var(--signal-primary)] border border-[var(--border-default)] dark:border-[var(--signal-primary-border)] font-semibold tracking-wide leading-none">
              {badge}
            </span>
          )}
        </div>
        {subtitle && (
          <p className="text-[10px] text-[var(--text-muted)] font-mono mt-0.5 leading-none">
            {subtitle}
          </p>
        )}
      </div>
    </div>
  );
};
