import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const ALLOWED_FAILURE_CATEGORIES = new Set([
  'TimeoutError',
  'AssertionError',
  'HttpOrNetworkError',
  'NavigationError',
  'ExecutionError',
]);

const ALLOWED_STATUSES = new Set([
  'passed',
  'failed',
  'timedOut',
  'skipped',
  'interrupted',
  'unknown',
]);

const MAX_FILE_LENGTH = 80;
const MAX_LABEL_LENGTH = 140;

function stripControlAndAnsi(input, replaceWithSpace = true) {
  const str = String(input ?? '');
  let out = '';
  for (let i = 0; i < str.length; i += 1) {
    const code = str.charCodeAt(i);
    if (code === 0x1b && str[i + 1] === '[') {
      // Skip ANSI CSI escape sequence ESC [ ... finalByte
      i += 2;
      while (i < str.length) {
        const seqCode = str.charCodeAt(i);
        if (seqCode >= 0x40 && seqCode <= 0x7e) break;
        i += 1;
      }
      continue;
    }
    if (code < 0x20 || code === 0x7f) {
      if (replaceWithSpace) out += ' ';
      continue;
    }
    if (code > 0x7e) continue;
    out += str[i];
  }
  return out;
}

function normalizeSpecFile(rawFile) {
  const cleaned = stripControlAndAnsi(rawFile, false)
    .trim()
    .split(/[?#]/)[0]
    .replace(/\\/g, '/');

  if (!cleaned) return 'unknown';

  const base = path.posix.basename(cleaned).replace(/[^A-Za-z0-9._-]/g, '_');
  if (!base || base === '.' || base === '..') return 'unknown';
  return base.slice(0, MAX_FILE_LENGTH);
}

function sanitizeLabel(rawValue, fallback = 'untitled', normalizedFile = null) {
  let text = stripControlAndAnsi(rawValue, true)
    .replace(/\s+/g, ' ')
    .trim();

  if (!text) return fallback;

  // Replace raw filesystem paths inside labels with normalized basename or placeholder
  text = text.replace(/(?:[A-Za-z]:\\|\/(?:Users|home|tmp|var|opt|etc|runner|workspace)\/)[^\s'"]+/g, (match) => {
    const fileCandidate = normalizeSpecFile(match);
    return normalizedFile && fileCandidate === normalizedFile ? normalizedFile : '[REDACTED_PATH]';
  });

  if (normalizedFile && text === normalizedFile) {
    return normalizedFile;
  }

  // Redact URLs, emails, auth headers, JWTs, key=value secrets, long hex, prefixed tokens, and opaque alphanumeric tokens
  text = text
    .replace(/\b(?:https?|wss?):\/\/\S+/gi, '[REDACTED_URL]')
    .replace(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g, '[REDACTED_EMAIL]')
    .replace(/\b(Bearer|Basic)\s+[A-Za-z0-9._~+/=-]+/gi, '$1 [REDACTED]')
    .replace(
      /\b(password|passwd|pwd|secret|token|cookie|authorization|auth|api[_-]?key|session|jwt|dsn|credential)\b\s*[:=]\s*("[^"]*"|'[^']*'|\S+)/gi,
      '$1=[REDACTED]'
    )
    .replace(/\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}(?:\.[A-Za-z0-9_-]+)?\b/g, '[REDACTED_JWT]')
    .replace(/\b[0-9a-fA-F]{20,}\b/g, '[REDACTED_HEX]')
    .replace(/\b(?:sk|pk|rk|ghp|gho|ghu|ghs|glpat|xoxb|xoxp|AKIA)[-_]?[A-Za-z0-9_=-]{12,}\b/g, '[REDACTED_TOKEN]')
    .replace(
      /\b(?=[A-Za-z0-9_+/=]{16,}\b)(?=[A-Za-z0-9_+/=]*[A-Za-z])(?=[A-Za-z0-9_+/=]*\d)[A-Za-z0-9_+/=]+\b/g,
      '[REDACTED_TOKEN]'
    )
    .replace(/\s+/g, ' ')
    .trim();

  if (!text) return fallback;
  if (text.length > MAX_LABEL_LENGTH) {
    return `${text.slice(0, MAX_LABEL_LENGTH - 3)}...`;
  }
  return text;
}

function normalizeStatus(rawStatus) {
  const value = String(rawStatus ?? 'unknown');
  return ALLOWED_STATUSES.has(value) ? value : 'unknown';
}

function classifyError(errorObj, status) {
  if (!errorObj || typeof errorObj !== 'object') {
    return status === 'timedOut' ? 'TimeoutError' : 'ExecutionError';
  }
  const text = `${String(errorObj.message || '')}\n${String(errorObj.stack || '')}`;
  let category = 'ExecutionError';
  if (/TimeoutError|Timed out|waiting for/i.test(text)) category = 'TimeoutError';
  else if (/expect\(|AssertionError|toHave|toBe|toEqual|toContain/i.test(text)) category = 'AssertionError';
  else if (/net::|ERR_|ECONNREFUSED|status\s+\d{3}|HTTP\s+\d{3}/i.test(text)) category = 'HttpOrNetworkError';
  else if (/goto|navigation|waitForURL/i.test(text)) category = 'NavigationError';
  return ALLOWED_FAILURE_CATEGORIES.has(category) ? category : 'ExecutionError';
}

function collectSpecs(suites, parentTitles = [], out = []) {
  if (!Array.isArray(suites)) return out;
  for (const suite of suites) {
    const nextTitles = suite.title ? [...parentTitles, suite.title] : parentTitles;
    const specList = Array.isArray(suite.specs) ? suite.specs : [];
    for (const spec of specList) {
      const testEntries = Array.isArray(spec.tests) ? spec.tests : [];
      for (const t of testEntries) {
        const results = Array.isArray(t.results) ? t.results : [];
        const lastResult = results.length > 0 ? results[results.length - 1] : null;
        const firstError = lastResult && Array.isArray(lastResult.errors) && lastResult.errors.length > 0
          ? lastResult.errors[0]
          : null;
        const durationMs = Math.max(0, Math.round(results.reduce((sum, r) => sum + (Number(r.duration) || 0), 0)));
        const file = normalizeSpecFile(spec.file || suite.file);
        const status = normalizeStatus(lastResult ? lastResult.status || t.status : t.status);
        const expectedStatus = normalizeStatus(t.expectedStatus || 'passed');
        const sanitizedSuite = nextTitles
          .map((segment) => sanitizeLabel(segment, '', file))
          .filter(Boolean)
          .join(' > ');

        out.push({
          file,
          suite: sanitizeLabel(sanitizedSuite, file, file),
          title: sanitizeLabel(spec.title, 'untitled', file),
          status,
          expectedStatus,
          durationMs,
          retries: Math.max(0, results.length - 1),
          failureCategory: spec.ok ? null : classifyError(firstError, status),
        });
      }
    }
    collectSpecs(suite.suites, nextTitles, out);
  }
  return out;
}

export function sanitizeReport(raw) {
  const specs = collectSpecs(raw?.suites);
  const rawStats = raw?.stats && typeof raw.stats === 'object' ? raw.stats : {};
  const unexpected = Number(rawStats.unexpected) || specs.filter((s) => s.failureCategory !== null).length;

  return {
    schemaVersion: 1,
    sanitized: true,
    overallStatus: unexpected === 0 ? 'passed' : 'failed',
    stats: {
      expected: Number(rawStats.expected) || specs.filter((s) => s.failureCategory === null && s.status !== 'skipped').length,
      unexpected,
      flaky: Number(rawStats.flaky) || 0,
      skipped: Number(rawStats.skipped) || specs.filter((s) => s.status === 'skipped').length,
      durationMs: Math.max(0, Math.round(Number(rawStats.duration) || specs.reduce((acc, s) => acc + s.durationMs, 0))),
    },
    specs,
  };
}

function main() {
  const inputPath = process.argv[2] || path.resolve('test-results', 'e2e-results.json');
  const outputPath = process.argv[3] || path.resolve('test-results', 'e2e-summary.json');
  if (!fs.existsSync(inputPath)) {
    throw new Error(`Raw Playwright JSON report not found at ${inputPath}`);
  }
  const raw = JSON.parse(fs.readFileSync(inputPath, 'utf8'));
  const sanitized = sanitizeReport(raw);
  fs.mkdirSync(path.dirname(outputPath), { recursive: true });
  fs.writeFileSync(outputPath, `${JSON.stringify(sanitized, null, 2)}\n`, 'utf8');
}

const isEntrypoint = process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === import.meta.url;
if (isEntrypoint) {
  main();
}
