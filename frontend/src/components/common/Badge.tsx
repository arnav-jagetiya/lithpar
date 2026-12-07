import React from 'react';

export type BadgeVariant = 'success' | 'warning' | 'error' | 'danger' | 'info' | 'neutral' | 'accent' | 'default';

interface BadgeProps {
  children: React.ReactNode;
  variant?: BadgeVariant;
  className?: string;
  dot?: boolean;
}

export const Badge: React.FC<BadgeProps> = ({
  children,
  variant = 'neutral',
  className = '',
  dot = false,
}) => {
  const normalizedVariant = variant === 'danger' ? 'error' : variant === 'default' ? 'neutral' : variant;

  const variantStyles: Record<string, { bg: string; text: string; dot: string; border: string }> = {
    success: {
      bg: 'bg-[var(--signal-primary-tint)]',
      text: 'text-[var(--signal-primary)]',
      dot: 'bg-[var(--signal-primary)]',
      border: 'border-[var(--signal-primary-border)]',
    },
    warning: {
      bg: 'bg-[var(--signal-amber-tint)]',
      text: 'text-[var(--signal-amber)]',
      dot: 'bg-[var(--signal-amber)]',
      border: 'border-[var(--signal-amber-border)]',
    },
    error: {
      bg: 'bg-[var(--signal-crimson-tint)]',
      text: 'text-[var(--signal-crimson)]',
      dot: 'bg-[var(--signal-crimson)]',
      border: 'border-[var(--signal-crimson-border)]',
    },
    info: {
      bg: 'bg-[var(--signal-accent-tint)]',
      text: 'text-[var(--signal-accent)]',
      dot: 'bg-[var(--signal-accent)]',
      border: 'border-[var(--signal-accent-border)]',
    },
    accent: {
      bg: 'bg-indigo-50 dark:bg-indigo-500/10',
      text: 'text-indigo-800 dark:text-indigo-400',
      dot: 'bg-indigo-500 dark:bg-indigo-400',
      border: 'border-indigo-300 dark:border-indigo-500/30',
    },
    neutral: {
      bg: 'bg-[var(--bg-raised)]',
      text: 'text-[var(--text-primary)]',
      dot: 'bg-[var(--text-secondary)]',
      border: 'border-[var(--border-default)]',
    },
  };

  const current = variantStyles[normalizedVariant] || variantStyles.neutral;

  return (
    <span
      className={`inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full text-xs font-medium border ${current.bg} ${current.text} ${current.border} ${className}`}
    >
      {dot && <span className={`w-1.5 h-1.5 rounded-full ${current.dot}`} />}
      {children}
    </span>
  );
};
