import React from 'react';

interface SelectProps extends React.SelectHTMLAttributes<HTMLSelectElement> {
  label?: string;
  error?: string;
  options: { value: string; label: string }[];
}

export const Select: React.FC<SelectProps> = ({
  label,
  error,
  options,
  className = '',
  id,
  ...props
}) => {
  const selectId = id || (label ? label.toLowerCase().replace(/\s+/g, '-') : undefined);
  const errorId = selectId ? `${selectId}-error` : undefined;

  return (
    <div className="w-full space-y-1.5">
      {label && (
        <label
          htmlFor={selectId}
          className="block text-xs font-semibold text-[var(--text-primary)]"
        >
          {label}
        </label>
      )}
      <select
        id={selectId}
        aria-invalid={error ? true : undefined}
        aria-describedby={error ? errorId : undefined}
        className={`w-full bg-[var(--bg-surface)] text-[var(--text-primary)] text-sm rounded-lg px-3.5 py-2 border transition-colors outline-none cursor-pointer shadow-xs disabled:opacity-50 disabled:cursor-not-allowed ${
          error
            ? 'border-[var(--signal-crimson)] focus:border-[var(--signal-crimson)] focus:ring-2 focus:ring-rose-500/20'
            : 'border-[var(--border-default)] focus:border-[var(--signal-primary)] focus:ring-2 focus:ring-[var(--signal-primary-tint)]'
        } ${className}`}
        {...props}
      >
        {options.map((opt) => (
          <option key={opt.value} value={opt.value} className="bg-[var(--bg-surface)] text-[var(--text-primary)]">
            {opt.label}
          </option>
        ))}
      </select>
      {error && <p id={errorId} className="text-xs text-[var(--signal-crimson)] font-medium">{error}</p>}
    </div>
  );
};
