import React from 'react';
import { NavLink } from 'react-router-dom';
import { useAuth } from '../../context/AuthContext';
import {
  LayoutDashboard,
  Package,
  Warehouse,
  Boxes,
  ShoppingCart,
  BookmarkCheck,
  ArrowLeftRight,
  ShieldAlert,
  ScrollText,
  Users,
  X,
} from 'lucide-react';
import { LithparLogo } from '../common/LithparLogo';

interface NavItem {
  name: string;
  path: string;
  icon: React.ReactNode;
  permission?: string;
  badge?: string;
}

interface SidebarProps {
  isOpen?: boolean;
  onClose?: () => void;
}

export const Sidebar: React.FC<SidebarProps> = ({ isOpen, onClose }) => {
  const { hasPermission } = useAuth();

  const navItems: NavItem[] = [
    {
      name: 'Overview',
      path: '/app/dashboard',
      icon: <LayoutDashboard className="w-4 h-4" />,
      permission: 'dashboard:view',
    },
    {
      name: 'Catalog',
      path: '/app/products',
      icon: <Package className="w-4 h-4" />,
      permission: 'product:view',
    },
    {
      name: 'Warehouses',
      path: '/app/warehouses',
      icon: <Warehouse className="w-4 h-4" />,
      permission: 'warehouse:view',
    },
    {
      name: 'Inventory & Ledger',
      path: '/app/inventory',
      icon: <Boxes className="w-4 h-4" />,
      permission: 'inventory:view',
    },
    {
      name: 'Orders',
      path: '/app/orders',
      icon: <ShoppingCart className="w-4 h-4" />,
      permission: 'order:view',
    },
    {
      name: 'Reservations',
      path: '/app/reservations',
      icon: <BookmarkCheck className="w-4 h-4" />,
      permission: 'reservation:view',
    },
    {
      name: 'Transfers',
      path: '/app/transfers',
      icon: <ArrowLeftRight className="w-4 h-4" />,
      permission: 'transfer:view',
    },
    {
      name: 'Reconciliation',
      path: '/app/reconciliation',
      icon: <ShieldAlert className="w-4 h-4" />,
      permission: 'inventory:discrepancy:view',
    },
    {
      name: 'Audit Trail',
      path: '/app/audit-logs',
      icon: <ScrollText className="w-4 h-4" />,
      permission: 'audit:view',
    },
    {
      name: 'Access & Team',
      path: '/app/team',
      icon: <Users className="w-4 h-4" />,
      permission: 'membership:view',
    },
  ];

  const visibleItems = navItems.filter((item) => !item.permission || hasPermission(item.permission));

  const sidebarContent = (
    <aside className="w-64 h-full bg-[var(--bg-surface)] border-r border-[var(--border-default)] flex flex-col justify-between select-none transition-colors">
      <div>
        {/* Brand Header */}
        <div className="h-16 flex items-center justify-between px-5 border-b border-[var(--border-default)]">
          <LithparLogo badge="ENTERPRISE" subtitle="v6.2 · PostgreSQL MVCC" />
          {onClose && (
            <button
              onClick={onClose}
              className="lg:hidden p-1.5 rounded-lg text-[var(--text-muted)] hover:text-[var(--text-primary)] hover:bg-[var(--bg-raised)]"
            >
              <X className="w-5 h-5" />
            </button>
          )}
        </div>

        {/* Navigation list */}
        <div className="px-3 py-4 space-y-1">
          <div className="px-3 pb-2 text-[10px] font-semibold text-[var(--text-muted)] uppercase tracking-wider font-mono">
            Command Modules
          </div>
          {visibleItems.map((item) => (
            <NavLink
              key={item.path}
              to={item.path}
              onClick={onClose}
              className={({ isActive }) =>
                `flex items-center justify-between px-3 py-2 rounded-lg text-xs font-medium transition-colors ${
                  isActive
                    ? 'bg-[var(--bg-raised)] dark:bg-[var(--signal-primary-tint)] text-[var(--signal-primary)] border border-[var(--signal-primary-border)] font-semibold shadow-xs'
                    : 'text-[var(--text-secondary)] hover:text-[var(--text-primary)] hover:bg-[var(--bg-card-hover)]'
                }`
              }
            >
              <div className="flex items-center gap-3">
                <span className="shrink-0">{item.icon}</span>
                <span>{item.name}</span>
              </div>
              {item.badge && (
                <span className="px-1.5 py-0.5 rounded text-[10px] bg-[var(--bg-raised)] text-[var(--text-primary)] font-mono">
                  {item.badge}
                </span>
              )}
            </NavLink>
          ))}
        </div>
      </div>

      {/* System Status Footer */}
      <div className="p-4 border-t border-[var(--border-default)]">
        <div className="p-3 rounded-xl bg-[var(--bg-subtle)] border border-[var(--border-default)] space-y-2">
          <div className="flex items-center justify-between text-[11px]">
            <span className="text-[var(--text-secondary)] font-medium">Engine Telemetry</span>
            <span className="flex items-center gap-1.5 text-[var(--signal-primary)] font-mono text-[10px] font-semibold">
              <span className="w-1.5 h-1.5 rounded-full bg-[var(--signal-primary)] animate-pulse" />
              SYNCHRONIZED
            </span>
          </div>
          <div className="text-[10px] text-[var(--text-muted)] font-mono">
            Isolation: REPEATABLE READ
          </div>
        </div>
      </div>
    </aside>
  );

  return (
    <>
      {/* Desktop static sidebar */}
      <div className="hidden lg:flex shrink-0">
        {sidebarContent}
      </div>

      {/* Mobile drawer overlay */}
      {isOpen && (
        <div className="lg:hidden fixed inset-0 z-50 flex">
          <div
            className="fixed inset-0 bg-black/75 backdrop-blur-sm animate-in fade-in"
            onClick={onClose}
          />
          <div className="relative z-10 animate-in slide-in-from-left duration-200">
            {sidebarContent}
          </div>
        </div>
      )}
    </>
  );
};
