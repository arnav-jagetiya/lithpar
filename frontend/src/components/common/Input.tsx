import React from 'react';

interface InputProps extends React.InputHTMLAttributes<HTMLInputElement> {
  label?: string;
  error?: string;
  helperText?: string;
  rightElement?: React.ReactNode;
  icon?: React.ReactNode;
}

export const Input: React.FC<InputProps> = ({
  label,
  error,
  helperText,
  rightElement,
  icon,
  className = '',
  id,
  ...props
}) => {
  const inputId = id || (label ? label.toLowerCase().replace(/\s+/g, '-') : undefined);
  const errorId = inputId ? `${inputId}-error` : undefined;
  const helperId = inputId ? `${inputId}-helper` : undefined;

  return (
    <div className="w-full space-y-1.5">
      {label && (
        <label
          htmlFor={inputId}
          className="block text-xs font-semibold text-[var(--text-primary)]"
        >
          {label}
        </label>
      )}
      <div className="relative flex items-center">
        {icon && (
          <div className="absolute left-3 flex items-center pointer-events-none text-[var(--text-muted)]">
            {icon}
          </div>
        )}
        <input
          id={inputId}
          aria-invalid={error ? true : undefined}
          aria-describedby={error ? errorId : helperText ? helperId : undefined}
          className={`w-full bg-[var(--bg-surface)] text-[var(--text-primary)] caret-[var(--text-primary)] text-sm rounded-lg py-2 border transition-colors outline-none placeholder:text-[var(--text-muted)] shadow-xs disabled:opacity-50 disabled:cursor-not-allowed ${
            icon ? 'pl-9 pr-3.5' : 'px-3.5'
          } ${
            rightElement ? 'pr-10' : ''
          } ${
            error
              ? 'border-[var(--signal-crimson)] focus:border-[var(--signal-crimson)] focus:ring-2 focus:ring-rose-500/20'
              : 'border-[var(--border-default)] focus:border-[var(--signal-primary)] focus:ring-2 focus:ring-[var(--signal-primary-tint)]'
          } ${className}`}
          {...props}
        />
        {rightElement && (
          <div className="absolute right-3 flex items-center text-[var(--text-muted)]">
            {rightElement}
          </div>
        )}
      </div>
      {error && <p id={errorId} className="text-xs text-[var(--signal-crimson)] font-medium">{error}</p>}
      {!error && helperText && (
        <p id={helperId} className="text-xs text-[var(--text-secondary)]">{helperText}</p>
      )}
    </div>
  );
};
