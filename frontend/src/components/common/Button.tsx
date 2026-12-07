import React from 'react';

export type ButtonVariant = 'primary' | 'secondary' | 'outline' | 'danger' | 'ghost';
export type ButtonSize = 'sm' | 'md' | 'lg';

export interface ButtonProps extends React.ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: ButtonVariant;
  size?: ButtonSize;
  isLoading?: boolean;
  loading?: boolean;
  icon?: React.ReactNode;
}

export const Button: React.FC<ButtonProps> = ({
  children,
  variant = 'primary',
  size = 'md',
  isLoading = false,
  loading = false,
  icon,
  className = '',
  disabled,
  ...props
}) => {
  const activeLoading = isLoading || loading;
  const sizeStyles: Record<ButtonSize, string> = {
    sm: 'px-3 py-1.5 text-xs rounded-md gap-1.5',
    md: 'px-4 py-2 text-sm rounded-lg gap-2',
    lg: 'px-5 py-2.5 text-base rounded-xl gap-2.5',
  };

  const variantStyles: Record<ButtonVariant, string> = {
    primary:
      'bg-[var(--signal-primary)] hover:bg-[var(--signal-primary-hover)] text-[var(--signal-primary-ink)] font-semibold border border-[var(--signal-primary)] shadow-xs hover:shadow-[0_0_15px_rgba(56,89,22,0.22)] dark:hover:shadow-[0_0_20px_rgba(198,243,107,0.35)]',
    secondary:
      'bg-[var(--bg-raised)] hover:bg-[var(--bg-elevated)] text-[var(--text-primary)] font-medium border border-[var(--border-default)]',
    outline:
      'bg-transparent hover:bg-[var(--bg-raised)] text-[var(--text-primary)] border border-[var(--border-default)]',
    danger:
      'bg-[var(--signal-crimson-tint)] hover:opacity-90 text-[var(--signal-crimson)] font-medium border border-[var(--signal-crimson-border)]',
    ghost:
      'bg-transparent hover:bg-[var(--bg-raised)] text-[var(--text-secondary)] hover:text-[var(--text-primary)] font-medium border border-transparent',
  };

  return (
    <button
      disabled={disabled || activeLoading}
      className={`inline-flex items-center justify-center transition-all duration-150 cursor-pointer disabled:cursor-not-allowed disabled:opacity-50 select-none active:scale-[0.98] active:brightness-95 focus-visible:ring-2 focus-visible:ring-offset-2 focus-visible:ring-[var(--signal-primary)] focus-visible:outline-none ${sizeStyles[size]} ${variantStyles[variant]} ${className}`}
      {...props}
    >
      {activeLoading ? (
        <svg
          className="animate-spin h-4 w-4 text-current"
          xmlns="http://www.w3.org/2000/svg"
          fill="none"
          viewBox="0 0 24 24"
        >
          <circle
            className="opacity-25"
            cx="12"
            cy="12"
            r="10"
            stroke="currentColor"
            strokeWidth="4"
          />
          <path
            className="opacity-75"
            fill="currentColor"
            d="M4 12a8 8 0 018-8V0C5.373 0 0 5.373 0 12h4zm2 5.291A7.962 7.962 0 014 12H0c0 3.042 1.135 5.824 3 7.938l3-2.647z"
          />
        </svg>
      ) : icon ? (
        <span className="shrink-0">{icon}</span>
      ) : null}
      {children}
    </button>
  );
};
