import React from 'react';

export const Table: React.FC<{ children: React.ReactNode; className?: string }> = ({
  children,
  className = '',
}) => {
  return (
    <div className={`w-full overflow-x-auto rounded-xl border border-[var(--border-default)] bg-[var(--bg-card)] shadow-xs ${className}`}>
      <table className="w-full text-left border-collapse text-sm">{children}</table>
    </div>
  );
};

export const TableHead: React.FC<{ children: React.ReactNode }> = ({ children }) => (
  <thead className="bg-[var(--bg-subtle)] border-b border-[var(--border-default)] text-[11px] uppercase font-semibold font-mono tracking-wider text-[var(--text-secondary)]">
    {children}
  </thead>
);

export const TableHeader: React.FC<{
  children: React.ReactNode;
  className?: string;
}> = ({ children, className = '' }) => (
  <th className={`px-4 py-3 text-[11px] font-semibold text-[var(--text-secondary)] ${className}`}>
    {children}
  </th>
);

export const TableBody: React.FC<{ children: React.ReactNode }> = ({ children }) => (
  <tbody className="divide-y divide-[var(--border-subtle)] text-[var(--text-primary)]">{children}</tbody>
);

export const TableRow: React.FC<{
  children: React.ReactNode;
  onClick?: () => void;
  className?: string;
}> = ({ children, onClick, className = '' }) => (
  <tr
    onClick={onClick}
    className={`transition-colors duration-100 ${
      onClick ? 'cursor-pointer hover:bg-[var(--bg-card-hover)]' : 'hover:bg-[var(--bg-card-hover)]/70'
    } ${className}`}
  >
    {children}
  </tr>
);

export const TableCell: React.FC<{
  children: React.ReactNode;
  className?: string;
}> = ({ children, className = '' }) => (
  <td className={`px-4 py-3 text-xs text-[var(--text-primary)] ${className}`}>{children}</td>
);
