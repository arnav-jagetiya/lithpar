import React from 'react';
import { Link, useInRouterContext } from 'react-router-dom';
import { AlertTriangle, ExternalLink, X } from 'lucide-react';
import type { ExpiredIdempotencyResource } from '../../utils/idempotency';

interface IdempotencyExpiredBannerProps {
  expired: ExpiredIdempotencyResource | null;
  message?: string | null;
  onDismiss?: () => void;
}

export const IdempotencyExpiredBanner: React.FC<IdempotencyExpiredBannerProps> = ({
  expired,
  message,
  onDismiss,
}) => {
  const inRouter = useInRouterContext();
  if (!expired) return null;

  return (
    <div
      role="alert"
      className="p-3 rounded-xl bg-amber-50 dark:bg-amber-500/10 border border-amber-300 dark:border-amber-500/30 text-amber-900 dark:text-amber-200 text-xs flex items-start justify-between gap-3"
    >
      <div className="flex items-start gap-2.5">
        <AlertTriangle className="w-4 h-4 text-amber-600 dark:text-amber-400 shrink-0 mt-0.5" />
        <div className="space-y-1">
          <p className="font-semibold">
            {message || 'This submission key has expired after the 24-hour idempotency retention window.'}
          </p>
          <div className="flex flex-wrap items-center gap-2 text-[11px] font-mono text-amber-800 dark:text-amber-300">
            {expired.resourceType && <span>Resource: {expired.resourceType}</span>}
            {expired.resourceId && <span>ID: {expired.resourceId}</span>}
            {expired.routePath &&
              (inRouter ? (
                <Link
                  to={expired.routePath}
                  className="inline-flex items-center gap-1 font-sans font-semibold underline text-[#147C68] dark:text-[#6CD8C0] hover:opacity-80"
                >
                  Verify Existing Record <ExternalLink className="w-3 h-3" />
                </Link>
              ) : (
                <a
                  href={expired.routePath}
                  className="inline-flex items-center gap-1 font-sans font-semibold underline text-[#147C68] dark:text-[#6CD8C0] hover:opacity-80"
                >
                  Verify Existing Record <ExternalLink className="w-3 h-3" />
                </a>
              ))}
          </div>
        </div>
      </div>
      {onDismiss && (
        <button
          type="button"
          onClick={onDismiss}
          aria-label="Dismiss expiration notice"
          className="p-1 rounded hover:bg-amber-200/50 dark:hover:bg-amber-500/20 text-amber-700 dark:text-amber-300 cursor-pointer"
        >
          <X className="w-3.5 h-3.5" />
        </button>
      )}
    </div>
  );
};
