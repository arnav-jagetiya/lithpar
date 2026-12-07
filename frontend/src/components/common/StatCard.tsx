import React from 'react';

interface StatCardProps {
  title: string;
  value: string | number;
  subtitle?: string;
  icon?: React.ReactNode;
  trend?: {
    value: string;
    positive?: boolean;
  };
  variant?: 'cyan' | 'emerald' | 'amber' | 'rose' | 'indigo' | 'default';
}

export const StatCard: React.FC<StatCardProps> = ({
  title,
  value,
  subtitle,
  icon,
  trend,
  variant = 'default',
}) => {
  const accentStyles: Record<string, { border: string; glow: string; text: string }> = {
    cyan: { border: 'border-[var(--signal-accent-border)]', glow: 'from-teal-500/10', text: 'text-[var(--signal-accent)]' },
    emerald: { border: 'border-[var(--signal-primary-border)]', glow: 'from-[#385916]/10', text: 'text-[var(--signal-primary)]' },
    amber: { border: 'border-[var(--signal-amber-border)]', glow: 'from-amber-500/10', text: 'text-[var(--signal-amber)]' },
    rose: { border: 'border-[var(--signal-crimson-border)]', glow: 'from-rose-500/10', text: 'text-[var(--signal-crimson)]' },
    indigo: { border: 'border-indigo-500/30 dark:border-indigo-500/20', glow: 'from-indigo-500/10', text: 'text-[var(--signal-indigo)]' },
    default: { border: 'border-[var(--border-default)]', glow: 'from-slate-500/5', text: 'text-[var(--text-secondary)]' },
  };

  const style = accentStyles[variant] || accentStyles.default;

  return (
    <div className={`relative overflow-hidden rounded-xl bg-[var(--bg-card)] border ${style.border} p-5 transition-all duration-200 shadow-xs hover:shadow-md dark:shadow-none`}>
      <div className={`absolute -right-8 -top-8 w-24 h-24 bg-gradient-to-br ${style.glow} to-transparent rounded-full blur-xl pointer-events-none`} />
      <div className="flex items-center justify-between">
        <span className="text-xs font-medium text-[var(--text-secondary)] tracking-wide uppercase">{title}</span>
        {icon && <div className={`${style.text} p-2 rounded-lg bg-[var(--bg-raised)] border border-[var(--border-default)]`}>{icon}</div>}
      </div>
      <div className="mt-3">
        <div className="text-2xl font-bold tracking-tight text-[var(--text-primary)] font-mono">{value}</div>
        {(subtitle || trend) && (
          <div className="mt-1 flex items-center gap-2 text-xs text-[var(--text-secondary)]">
            {trend && (
              <span className={`font-semibold ${trend.positive ? 'text-[var(--signal-primary)]' : 'text-[var(--signal-crimson)]'}`}>
                {trend.value}
              </span>
            )}
            {subtitle && <span>{subtitle}</span>}
          </div>
        )}
      </div>
    </div>
  );
};
