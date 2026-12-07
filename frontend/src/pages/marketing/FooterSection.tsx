import React from 'react';
import { Link } from 'react-router-dom';
import { LithparLogo } from '../../components/common/LithparLogo';

export const FooterSection: React.FC = () => {
  return (
    <footer className="border-t border-[var(--border-default)] bg-[var(--bg-raised)] dark:bg-[var(--bg-canvas)] text-[var(--text-secondary)] py-16 px-6 transition-colors">
      <div className="max-w-7xl mx-auto flex flex-col md:flex-row items-start justify-between gap-10">
        <div className="space-y-4 max-w-sm">
          <LithparLogo markClassName="w-7 h-7" subtitle="Every movement. Accounted for." />
          <p className="text-xs text-[var(--text-secondary)] leading-relaxed">
            Enterprise inventory intelligence and multi-warehouse operations platform. Authoritative scheduled &amp; on-demand MVCC reconciliation, serialized reservation locks, and immutable ledger auditability.
          </p>
          <div className="text-[11px] font-mono text-[var(--text-muted)]">
            PostgreSQL 16 · Spring Boot 4.1.2 · Java 21 · React 19 · Vite 8
          </div>
        </div>

        <div className="grid grid-cols-2 sm:grid-cols-3 gap-10 text-xs">
          <div className="space-y-3">
            <div className="font-semibold text-[var(--text-primary)] uppercase tracking-wider text-[11px] font-mono">
              Capabilities
            </div>
            <ul className="space-y-2">
              <li><a href="#capabilities" className="hover:text-[var(--signal-primary)]">Multi-Warehouse Mesh</a></li>
              <li><a href="#capabilities" className="hover:text-[var(--signal-primary)]">Inventory Ledger</a></li>
              <li><a href="#capabilities" className="hover:text-[var(--signal-primary)]">Active Reservations</a></li>
              <li><a href="#integrity" className="hover:text-[var(--signal-primary)]">Reconciliation Engine</a></li>
            </ul>
          </div>

          <div className="space-y-3">
            <div className="font-semibold text-[var(--text-primary)] uppercase tracking-wider text-[11px] font-mono">
              Architecture
            </div>
            <ul className="space-y-2">
              <li><a href="#architecture" className="hover:text-[var(--signal-primary)]">Modular Monolith</a></li>
              <li><a href="#architecture" className="hover:text-[var(--signal-primary)]">PostgreSQL Source of Truth</a></li>
              <li><a href="#architecture" className="hover:text-[var(--signal-primary)]">Advisory Locks (ADR-003)</a></li>
              <li><a href="#architecture" className="hover:text-[var(--signal-primary)]">Prometheus Telemetry (ADR-014)</a></li>
            </ul>
          </div>

          <div className="space-y-3">
            <div className="font-semibold text-[var(--text-primary)] uppercase tracking-wider text-[11px] font-mono">
              Operations
            </div>
            <ul className="space-y-2">
              <li><Link to="/login" className="hover:text-[var(--signal-primary)]">Operations Console</Link></li>
              <li><Link to="/login?demo=true" className="hover:text-[var(--signal-primary)]">Explore Live Demo</Link></li>
              <li><a href="#storytelling" className="hover:text-[var(--signal-primary)]">Storytelling Lab</a></li>
              <li><span className="text-[var(--signal-primary)] flex items-center gap-1.5"><span className="w-1.5 h-1.5 rounded-full bg-[var(--signal-primary)] animate-pulse" /> All Systems Nominal</span></li>
            </ul>
          </div>
        </div>
      </div>
    </footer>
  );
};
