# LITHPAR — Project Overview

> **Historical/superseded design record:** This document preserves preliminary design decisions and historical context. Statements that implementation has not started or that R1A questions remain unresolved are historical, not current project status. For the authoritative current state, see the [Engineering Blueprint](../architecture/ENGINEERING_BLUEPRINT.md), [accepted ADRs](../architecture/adr/), [R1A backlog](../plans/r1a/R1A_TASK_BACKLOG.md), and [R1A verification matrix](../plans/r1a/R1A_VERIFICATION_MATRIX.md). Deferred R1B/R2/R3 scope remains unchanged.

## Project Name

**LITHPAR** *(internal engineering codename: `STOCKGUARD`)* — *"Every movement. Accounted for."*

## Purpose

LITHPAR is an enterprise high-concurrency inventory intelligence and order reservation platform designed for retailers and distributors. It provides reliable, transactionally consistent inventory management across multiple warehouses with full auditability.

## Primary Engineering Objective

Demonstrate strong backend engineering through:

- **Transactional consistency** — atomic inventory operations backed by PostgreSQL
- **Concurrent inventory operations** — safe handling of simultaneous stock mutations
- **Database integrity** — enforced invariants at the schema and application level
- **Idempotency** — safe retry semantics for all mutating API operations
- **Auditability** — append-only ledger and audit logging for every state change
- **Testing** — comprehensive unit, integration, and performance test coverage
- **Performance verification** — load testing to validate behavior under concurrency

## Target Users

Retailers and distributors managing multi-warehouse inventory who require:

- Accurate, real-time inventory balances across warehouses
- Order reservation guarantees with expiration semantics
- Full audit trails for inventory movements
- An operations dashboard for monitoring inventory health

## Technology Stack Summary

| Layer | Technology | Status |
|---|---|---|
| Language | Java 21 | **Accepted Decision** |
| Framework | Spring Boot | **Accepted Decision** |
| Build Tool | Maven | **Accepted Decision** |
| Database | PostgreSQL | **Accepted Decision** |
| Frontend | React, TypeScript, Vite | **Accepted Decision** |
| Containerization | Docker | **Accepted Decision** |
| Unit/Integration Testing | JUnit 5, Testcontainers | **Accepted Decision** |
| Performance Testing | k6 | **Accepted Decision** |

## Architecture Summary

| Aspect | Decision | Status |
|---|---|---|
| Architecture style | Modular monolith | **Accepted Decision** |
| Multi-organization scope | Single-organization launch with organization-aware schema; full SaaS multi-tenancy deferred | **Accepted Decision** |
| API approach | API-first backend (REST) | **Accepted Decision** |
| Frontend | Operations dashboard (React/TypeScript/Vite) | **Accepted Decision** |
| Data authority | PostgreSQL is the single source of truth for inventory state | **Accepted Decision** |

> [!IMPORTANT]
> LITHPAR follows a modular monolith architecture — not microservices. All domain modules run within a single deployable unit, communicating via in-process calls. This is a deliberate architectural decision to reduce operational complexity while maintaining clear module boundaries.

## Current Status

**Architecture and design phase — implementation has not yet started.**

All decisions documented in the project bible are either accepted architectural decisions, proposed designs awaiting validation, or unresolved open questions. No code has been written, no tests have been executed, and no infrastructure has been provisioned.
