import React from 'react';
import { Link } from 'react-router-dom';
import { ShieldAlert } from 'lucide-react';
import { useAuth } from '../../context/AuthContext';
import { Card } from '../common/Card';
import { Button } from '../common/Button';

interface RequirePermissionProps {
  permission: string;
  moduleName?: string;
  children: React.ReactNode;
}

/**
 * UI route guard preventing direct URL access to unauthorized console modules.
 * Note: Authoritative RBAC enforcement always executes on the backend via @PreAuthorize.
 */
export const RequirePermission: React.FC<RequirePermissionProps> = ({
  permission,
  moduleName = 'this module',
  children,
}) => {
  const { hasPermission, role } = useAuth();

  if (!hasPermission(permission)) {
    return (
      <div className="max-w-xl mx-auto py-12">
        <Card className="p-6 space-y-4 border-[var(--signal-crimson-border)] bg-[var(--bg-surface)]">
          <div className="flex items-start gap-3">
            <div className="p-2.5 rounded-xl bg-[var(--signal-crimson-tint)] text-[var(--signal-crimson)] shrink-0">
              <ShieldAlert className="w-5 h-5" />
            </div>
            <div className="space-y-1">
              <h1 className="text-base font-bold text-[var(--text-primary)]">
                Access Restricted
              </h1>
              <p className="text-xs text-[var(--text-secondary)] leading-relaxed">
                Your current role ({role || 'UNASSIGNED'}) lacks the{' '}
                <code className="font-mono text-[var(--signal-accent)]">{permission}</code>{' '}
                permission required to view {moduleName}.
              </p>
            </div>
          </div>
          <div className="flex justify-end">
            <Link to="/app/dashboard">
              <Button variant="secondary" size="sm">Return to Overview</Button>
            </Link>
          </div>
        </Card>
      </div>
    );
  }

  return <>{children}</>;
};
