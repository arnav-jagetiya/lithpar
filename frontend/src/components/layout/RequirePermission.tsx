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
        <Card className="p-6 space-y-4 border-rose-500/30 bg-white dark:bg-[#111A17]">
          <div className="flex items-start gap-3">
            <div className="p-2.5 rounded-xl bg-rose-500/10 text-rose-600 dark:text-rose-400 shrink-0">
              <ShieldAlert className="w-5 h-5" />
            </div>
            <div className="space-y-1">
              <h1 className="text-base font-bold text-[#18231D] dark:text-[#EEF3EA]">
                Access Restricted
              </h1>
              <p className="text-xs text-[#657369] dark:text-[#9AA99E] leading-relaxed">
                Your current role ({role || 'UNASSIGNED'}) lacks the{' '}
                <code className="font-mono text-[#147C68] dark:text-[#6CD8C0]">{permission}</code>{' '}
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
