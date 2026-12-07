# LITHPAR — Brand Identity, Typography & Accessibility Specification

- **Direction:** Direction 1 — *Strata Monolith* (Evolved Mineral & Signal)
- **Canonical Tagline:** *"Every movement. Accounted for."*
- **Architecture Boundary:** **Brand-First UI & Documentation Decoupling** — **LITHPAR** is the public product identity across UI surfaces, emblem, favicon, typography, OpenAPI metadata, and customer-facing documentation, while backend Java packages (`com.stockguard.*`), PostgreSQL database/roles (`stockguard`, `stockguard_owner`, `stockguard_app`), environment variables (`STOCKGUARD_*`), CSRF/refresh cookies (`X-StockGuard-CSRF`, `__Secure-stockguard_refresh`), and Prometheus metrics (`stockguard_*`) preserve the stable `stockguard` engineering namespace.

---

## 1. Visual Emblem & Favicon System

- **Emblem Concept ("The Cleaved Monolith"):** Two 180-degree congruent mineral strata blocks separated by a calibrated diagonal cleavage channel containing a central square Signal calibration pip.
- **Implementation:**
  - Reusable UI mark & lockup: [LithparLogo.tsx](../../frontend/src/components/common/LithparLogo.tsx) (`LithparMark` + `LithparLogo`)
  - Browser favicon (`16x16`+ scalable): [favicon.svg](../../frontend/public/favicon.svg)
- **Clear-Space & Minimum Sizing:** Maintain `1X` clear space (cap height of `L`) on all four sides. Minimum horizontal lockup width is `110px`; standalone tile emblem scales cleanly down to `16px`.

---

## 2. Typography & Font Licensing

All brand webfonts are **self-hosted inside the Vite static bundle** via `@fontsource-variable/*` WOFF2 packages, eliminating external CDN dependencies and ensuring strict compliance with Nginx CSP `font-src 'self'`.

| Role | Package & Version | Font Family CSS Stack | License | Usage Scope |
| :--- | :--- | :--- | :--- | :--- |
| **Display & Headings** | `@fontsource-variable/archivo` (`^5.3.1`) | `"Archivo Variable", "Inter Variable", ...` | **SIL Open Font License 1.1 (`OFL-1.1`)** | Wordmark, `h1`–`h6`, editorial headlines (`-0.025em` tracking) |
| **UI & Dense Tables** | `@fontsource-variable/inter` (`^5.3.1`) | `"Inter Variable", -apple-system, ...` | **SIL Open Font License 1.1 (`OFL-1.1`)** | Body copy, navigation, forms, buttons (`cv02, cv03, cv04, cv11`) |
| **Ledger & Telemetry** | `@fontsource-variable/jetbrains-mono` (`^5.3.1`) | `"JetBrains Mono Variable", ui-monospace, ...` | **SIL Open Font License 1.1 (`OFL-1.1`)** | `NUMERIC(19,4)` quantities (`tabular-nums`), SKUs, bay codes, audit hashes |

Provenance: Installed locally via npm from the official Fontsource packages (`node_modules/@fontsource-variable/{archivo,inter,jetbrains-mono}`), each carrying `OFL-1.1` licensing permitting unrestricted commercial, enterprise SaaS, and open-source redistribution.

---

## 3. Evolved *Mineral & Signal* Tokens & Verified WCAG 2.1 Contrast

Single source of truth: CSS custom properties in [index.css](../../frontend/src/index.css) mirrored in [tokens.ts](../../frontend/src/styles/tokens.ts).

### Light Mode (*Warm Mineral*)

| Token | HEX | Surface Tested | Verified Ratio | WCAG Status | Evolution Note |
| :--- | :--- | :--- | :---: | :---: | :--- |
| `--bg-canvas` | `#F4F5EF` | — | — | — | Warm Limestone (preserved) |
| `--bg-surface` | `#FFFFFF` | — | — | — | Porcelain (preserved) |
| `--bg-raised` | `#E9EEE6` | — | — | — | Tumbled Stone (preserved) |
| `--text-primary` | `#18231D` | `#FFFFFF` / `#F4F5EF` | `16.19:1` / `14.77:1` | **AAA** | Preserved |
| `--text-secondary` | `#526057` | `#F4F5EF` / `#E9EEE6` | `6.04:1` / `5.63:1` | **AA** | Evolved from `#657369` (which scored `4.24:1` on `#E9EEE6`) |
| `--text-muted` | `#5B695F` | `#FFFFFF` / `#F4F5EF` / `#E9EEE6` | `5.78:1` / `5.28:1` / `4.91:1` | **AA** | Replaced `#8A988E` (which failed at `2.75:1` / `3.02:1`) |
| `--signal-primary` | `#385916` | `#FFFFFF` / `#F4F5EF` / `#E9EEE6` | `8.05:1` / `7.34:1` / `6.84:1` | **AAA / AA** | *Deep Moss* replacing `#456B1F`; `#FFFFFF` button ink = `8.05:1` (**AAA**) |
| `--signal-accent` | `#116A59` | `#FFFFFF` / `#F4F5EF` / `#E9EEE6` | `6.50:1` / `5.93:1` / `5.52:1` | **AA** | *Deep Teal* darkened from `#147C68` (which scored `4.34:1` on `#E9EEE6`) |
| `--signal-amber` | `#9A4307` | `#FFFBEB` / `#F4F5EF` / `#E9EEE6` | `6.37:1` / `6.02:1` / `5.61:1` | **AA** | *Amber Resin* darkened from `#B45309` (which scored `4.27:1` on `#E9EEE6`) |
| `--signal-crimson` | `#BE123C` | `#FEF2F2` / `#F4F5EF` / `#E9EEE6` | `5.75:1` / `5.73:1` / `5.34:1` | **AA** | Ruby Oxide (preserved) |

### Dark Mode (*Midnight Mineral*)

| Token | HEX | Surface Tested | Verified Ratio | WCAG Status | Evolution Note |
| :--- | :--- | :--- | :---: | :---: | :--- |
| `--bg-canvas` | `#0B100F` | — | — | — | Carbon Basalt (preserved) |
| `--bg-surface` | `#111A17` | — | — | — | Deep Pine Charcoal (preserved) |
| `--bg-subtle` | `#16221E` | — | — | — | Muted Pine (preserved) |
| `--text-primary` | `#EEF3EA` | `#0B100F` / `#111A17` | `17.02:1` / `15.75:1` | **AAA** | Preserved |
| `--text-secondary` | `#9AA99E` | `#111A17` | `7.22:1` | **AAA** | Preserved |
| `--text-muted` | `#839689` | `#111A17` / `#16221E` / `#1B2922` | `5.65:1` / `5.22:1` / `4.82:1` | **AA** | Evolved from `#6C7D71` (`4.06:1` on `#111A17`); passes `>= 4.5:1` across raised dark cards |
| `--signal-primary` | `#C6F36B` | `#111A17` / ink `#0B100F` | `13.88:1` / `15.00:1` | **AAA** | Signal Lime (preserved; paired strictly with `#0B100F` ink on filled CTAs) |
| `--signal-accent` | `#6CD8C0` | `#111A17` | `10.32:1` | **AAA** | Signal Mint (preserved) |
| `--signal-amber` | `#F59E0B` | `#111A17` | `8.26:1` | **AAA** | Signal Amber (preserved) |
| `--signal-crimson` | `#FB7185` | `#111A17` | `6.59:1` | **AA** | Elevated from `#F43F5E` (`4.83:1`) for crisp small-text table readability |
