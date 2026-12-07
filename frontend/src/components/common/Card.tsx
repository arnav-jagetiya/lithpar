import React from 'react';

interface CardProps {
  children: React.ReactNode;
  className?: string;
  glow?: boolean;
  raised?: boolean;
  onClick?: () => void;
}

export const Card: React.FC<CardProps> = ({
  children,
  className = '',
  glow = false,
  raised = false,
  onClick,
}) => {
  return (
    <div
      onClick={onClick}
      className={`rounded-xl border transition-all duration-200 ${
        raised
          ? 'bg-[var(--bg-raised)] border-[var(--border-default)]'
          : 'bg-[var(--bg-card)] border-[var(--border-default)]'
      } shadow-xs p-5 ${
        glow
          ? 'shadow-[0_0_25px_rgba(198,243,107,0.12)] border-[var(--border-accent)]'
          : 'hover:border-[var(--border-accent)]'
      } ${onClick ? 'cursor-pointer hover:bg-[var(--bg-card-hover)]' : ''} ${className}`}
    >
      {children}
    </div>
  );
};
