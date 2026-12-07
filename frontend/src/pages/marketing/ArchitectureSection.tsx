import React from 'react';
import { Card } from '../../components/common/Card';
import { Server, Database, Network } from 'lucide-react';

export const ArchitectureSection: React.FC = () => {
  return (
    <section id="architecture" className="py-24 px-6 max-w-7xl mx-auto border-t border-[var(--border-default)] transition-colors">
      <div className="text-center space-y-3 mb-16">
        <span className="text-xs font-mono uppercase tracking-wider text-[var(--signal-primary)] font-bold">
          System Architecture
        </span>
        <h2 className="text-3xl sm:text-4xl font-extrabold text-[var(--text-primary)] tracking-tight">
          Radical simplicity: The authoritative modular monolith
        </h2>
        <p className="text-sm text-[var(--text-secondary)] max-w-xl mx-auto">
          LITHPAR intentionally rejects microservice sprawl. All business domains reside in a single coherent Java 21 Spring Boot core with compile-time isolation and sub-millisecond in-process transactional boundaries.
        </p>
      </div>

      <div className="grid grid-cols-1 md:grid-cols-3 gap-6">
        <Card className="space-y-3 hover:border-[#456B1F]/40 dark:hover:border-[#C6F36B]/40 transition-all">
          <div className="w-10 h-10 rounded-xl bg-[var(--bg-raised)] border border-[var(--border-default)] flex items-center justify-center text-[var(--signal-primary)]">
            <Server className="w-5 h-5" />
          </div>
          <h3 className="text-base font-bold text-[var(--text-primary)] tracking-tight">Spring Boot 4.1 & Java 21</h3>
          <p className="text-xs text-[var(--text-secondary)] leading-relaxed">
            Strict package encapsulation across catalog, warehouse, inventory ledger, orders, reservations, transfers, and security modules. Zero distributed transaction overhead.
          </p>
        </Card>

        <Card className="space-y-3 hover:border-[#456B1F]/40 dark:hover:border-[#C6F36B]/40 transition-all">
          <div className="w-10 h-10 rounded-xl bg-[var(--bg-raised)] border border-[var(--border-default)] flex items-center justify-center text-[var(--signal-accent)]">
            <Database className="w-5 h-5" />
          </div>
          <h3 className="text-base font-bold text-[var(--text-primary)] tracking-tight">PostgreSQL 16 Source of Truth</h3>
          <p className="text-xs text-[var(--text-secondary)] leading-relaxed">
            Flyway-versioned relational schema with composite foreign keys, check constraints, partial unique active indexes, and MATCH SIMPLE organization scoping.
          </p>
        </Card>

        <Card className="space-y-3 hover:border-[#456B1F]/40 dark:hover:border-[#C6F36B]/40 transition-all">
          <div className="w-10 h-10 rounded-xl bg-[var(--bg-raised)] border border-[var(--border-default)] flex items-center justify-center text-[var(--signal-primary)]">
            <Network className="w-5 h-5" />
          </div>
          <h3 className="text-base font-bold text-[var(--text-primary)] tracking-tight">3-Network Production Topology</h3>
          <p className="text-xs text-[var(--text-secondary)] leading-relaxed">
            Strict Docker network isolation separates public ingress, database communication, and Prometheus scrape traffic. Prometheus has zero network route to PostgreSQL.
          </p>
        </Card>
      </div>
    </section>
  );
};
