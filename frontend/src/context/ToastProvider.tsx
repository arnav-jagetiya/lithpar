import React, { useState, useCallback, useMemo } from 'react';
import { CheckCircle2, AlertTriangle, AlertCircle, Info, X } from 'lucide-react';
import {
  ToastActionsContext,
  ToastStateContext,
  type ToastItem,
  type ToastActions,
} from './ToastContext';

export const ToastProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [toasts, setToasts] = useState<ToastItem[]>([]);

  const removeToast = useCallback((id: string) => {
    setToasts((prev) => prev.filter((t) => t.id !== id));
  }, []);

  const addToast = useCallback(
    ({ type, title, description, duration = 4000 }: Omit<ToastItem, 'id'>) => {
      const id = `${Date.now()}-${Math.random().toString(36).substring(2, 9)}`;
      const newToast: ToastItem = { id, type, title, description, duration };

      setToasts((prev) => [...prev, newToast]);

      if (duration > 0) {
        setTimeout(() => {
          removeToast(id);
        }, duration);
      }
    },
    [removeToast]
  );

  const success = useCallback((title: string, description?: string) => {
    addToast({ type: 'success', title, description });
  }, [addToast]);

  const error = useCallback((title: string, description?: string) => {
    addToast({ type: 'error', title, description, duration: 6000 });
  }, [addToast]);

  const warning = useCallback((title: string, description?: string) => {
    addToast({ type: 'warning', title, description, duration: 5000 });
  }, [addToast]);

  const info = useCallback((title: string, description?: string) => {
    addToast({ type: 'info', title, description });
  }, [addToast]);

  const actions = useMemo<ToastActions>(
    () => ({
      addToast,
      removeToast,
      success,
      error,
      warning,
      info,
    }),
    [addToast, removeToast, success, error, warning, info]
  );

  return (
    <ToastActionsContext.Provider value={actions}>
      <ToastStateContext.Provider value={toasts}>
        {children}
        <div
          aria-live="polite"
          className="fixed bottom-4 right-4 z-50 flex flex-col gap-2 max-w-sm w-full pointer-events-none"
        >
          {toasts.map((toast) => {
            const typeConfig = {
              success: {
                icon: <CheckCircle2 className="w-5 h-5 text-[var(--signal-primary)] shrink-0" />,
                border: 'border-[var(--signal-primary-border)]',
                bg: 'bg-[var(--bg-surface)]',
              },
              error: {
                icon: <AlertCircle className="w-5 h-5 text-[var(--signal-crimson)] shrink-0" />,
                border: 'border-[var(--signal-crimson-border)]',
                bg: 'bg-[var(--bg-surface)]',
              },
              warning: {
                icon: <AlertTriangle className="w-5 h-5 text-[var(--signal-amber)] shrink-0" />,
                border: 'border-[var(--signal-amber-border)]',
                bg: 'bg-[var(--bg-surface)]',
              },
              info: {
                icon: <Info className="w-5 h-5 text-[var(--signal-accent)] shrink-0" />,
                border: 'border-[var(--signal-accent-border)]',
                bg: 'bg-[var(--bg-surface)]',
              },
            }[toast.type];

            return (
              <div
                key={toast.id}
                role="alert"
                className={`pointer-events-auto flex items-start gap-3 p-3.5 rounded-xl border shadow-lg backdrop-blur-md transition-all duration-200 transform translate-y-0 animate-in fade-in slide-in-from-top-3 sm:slide-in-from-bottom-3 ${typeConfig.border} ${typeConfig.bg}`}
              >
                {typeConfig.icon}
                <div className="flex-1 min-w-0">
                  <p className="text-sm font-semibold text-[var(--text-primary)]">{toast.title}</p>
                  {toast.description && (
                    <p className="text-xs text-[var(--text-secondary)] mt-0.5 leading-relaxed">{toast.description}</p>
                  )}
                </div>
                <button
                  onClick={() => removeToast(toast.id)}
                  className="text-[var(--text-muted)] hover:text-[var(--text-primary)] p-0.5 rounded transition-colors cursor-pointer"
                  aria-label="Dismiss notification"
                >
                  <X className="w-4 h-4" />
                </button>
              </div>
            );
          })}
        </div>
      </ToastStateContext.Provider>
    </ToastActionsContext.Provider>
  );
};
