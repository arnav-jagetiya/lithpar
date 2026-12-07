import React from 'react';
import { Check } from 'lucide-react';

export const IntegritySection: React.FC = () => {
  return (
    <section id="integrity" className="py-24 px-6 max-w-7xl mx-auto border-t border-[var(--border-default)] transition-colors">
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-12 items-center">
        <div className="space-y-6">
          <div className="space-y-2">
            <span className="text-xs font-mono uppercase tracking-wider text-[var(--signal-primary)] font-bold">
              Zero-Trust Reconciliation
            </span>
            <h2 className="text-3xl sm:text-4xl font-extrabold text-[var(--text-primary)] tracking-tight">
              Why traditional WMS systems silently lose stock
            </h2>
          </div>

          <p className="text-sm text-[var(--text-secondary)] leading-relaxed">
            Standard warehouse management systems rely on separate caching layers (Redis) and asynchronous messaging queues (Kafka). Under high concurrent load or transient network faults, message drops and race conditions produce phantom inventory that operators only discover weeks later during physical counts.
          </p>

          <div className="space-y-4">
            <div className="flex items-start gap-3">
              <div className="w-6 h-6 rounded-md bg-[#E9EEE6] dark:bg-[#C6F36B]/15 border border-[#D9E1D7] dark:border-[#C6F36B]/30 flex items-center justify-center text-[var(--signal-primary)] shrink-0 mt-0.5">
                <Check className="w-3.5 h-3.5" />
              </div>
              <div>
                <h4 className="text-sm font-semibold text-[var(--text-primary)]">
                  PostgreSQL Serializable & Repeatable Read
                </h4>
                <p className="text-xs text-[var(--text-secondary)]">
                  Transactions execute under strict snapshot isolation. Stale reads cannot mutate balances, and concurrent updates are resolved deterministically.
                </p>
              </div>
            </div>

            <div className="flex items-start gap-3">
              <div className="w-6 h-6 rounded-md bg-[#E9EEE6] dark:bg-[#6CD8C0]/15 border border-[#D9E1D7] dark:border-[#6CD8C0]/30 flex items-center justify-center text-[var(--signal-accent)] shrink-0 mt-0.5">
                <Check className="w-3.5 h-3.5" />
              </div>
              <div>
                <h4 className="text-sm font-semibold text-[var(--text-primary)]">
                  PostgreSQL Transaction-Scoped Advisory Locks
                </h4>
                <p className="text-xs text-[var(--text-secondary)]">
                  Coordination between multiple application nodes uses native PostgreSQL advisory locks (<code className="text-[var(--signal-primary)]">pg_try_advisory_xact_lock</code>) with microsecond latency and zero lock contention leaks.
                </p>
              </div>
            </div>

            <div className="flex items-start gap-3">
              <div className="w-6 h-6 rounded-md bg-[#E9EEE6] dark:bg-[#C6F36B]/15 border border-[#D9E1D7] dark:border-[#C6F36B]/30 flex items-center justify-center text-[var(--signal-primary)] shrink-0 mt-0.5">
                <Check className="w-3.5 h-3.5" />
              </div>
              <div>
                <h4 className="text-sm font-semibold text-[var(--text-primary)]">
                  Optimistic Concurrency Control (OCC)
                </h4>
                <p className="text-xs text-[var(--text-secondary)]">
                  Every discrepancy record tracks an integer <code className="text-[var(--signal-primary)]">version</code> field. Concurrent operator triage and automated background sweeps can never overwrite each other.
                </p>
              </div>
            </div>
          </div>
        </div>

        {/* Comparison Table Card */}
        <div className="rounded-2xl bg-[var(--bg-surface)] border border-[var(--border-default)] p-6 space-y-4 shadow-xl">
          <div className="flex items-center justify-between pb-3 border-b border-[var(--border-default)] text-xs font-mono">
            <span className="text-[var(--text-muted)] uppercase font-semibold">Architecture Invariant</span>
            <span className="text-[var(--signal-primary)] font-bold">LITHPAR LIVING WAREHOUSE</span>
          </div>

          <div className="space-y-3 font-mono text-xs">
            <div className="flex items-center justify-between py-2 border-b border-[#D9E1D7]/60 dark:border-[#26362E]/60">
              <span className="text-[var(--text-secondary)]">Source of Truth</span>
              <span className="text-[var(--signal-primary)] font-semibold">PostgreSQL 16 MVCC</span>
            </div>
            <div className="flex items-center justify-between py-2 border-b border-[#D9E1D7]/60 dark:border-[#26362E]/60">
              <span className="text-[var(--text-secondary)]">External Cache Sprawl</span>
              <span className="text-[var(--signal-primary)] font-semibold">Zero (Eliminated)</span>
            </div>
            <div className="flex items-center justify-between py-2 border-b border-[#D9E1D7]/60 dark:border-[#26362E]/60">
              <span className="text-[var(--text-secondary)]">Balance Integrity</span>
              <span className="text-[var(--signal-primary)] font-semibold">100% Verifiable via Ledger</span>
            </div>
            <div className="flex items-center justify-between py-2 border-b border-[#D9E1D7]/60 dark:border-[#26362E]/60">
              <span className="text-[var(--text-secondary)]">Reconciliation Engine</span>
              <span className="text-[var(--signal-primary)] font-semibold">Scheduled &amp; On-Demand (REPEATABLE READ)</span>
            </div>
            <div className="flex items-center justify-between py-2 border-b border-[#D9E1D7]/60 dark:border-[#26362E]/60">
              <span className="text-[var(--text-secondary)]">Tenant Isolation</span>
              <span className="text-[var(--signal-primary)] font-semibold">Database Schema FK & Keys</span>
            </div>
            <div className="flex items-center justify-between py-2">
              <span className="text-[var(--text-secondary)]">Telemetry Export</span>
              <span className="text-[var(--signal-primary)] font-semibold">14 Standardized Prometheus Gauges</span>
            </div>
          </div>
        </div>
      </div>
    </section>
  );
};
