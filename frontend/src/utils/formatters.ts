const SCALE = 10_000n;
const MAX_INTEGER_DIGITS = 15;
const MAX_FRACTION_DIGITS = 4;
const DECIMAL_PATTERN = /^([+-])?(\d+)(?:\.(\d+))?$/;

export interface DecimalValidationOptions {
  allowFractional?: boolean;
  allowNegative?: boolean;
  allowZero?: boolean;
  fieldName?: string;
}

/**
 * Parses a decimal string or number into a fixed-point BigInt scaled by 10^4 (NUMERIC(19,4)).
 * Throws an Error if the input is malformed, uses scientific notation, or exceeds 15 integer / 4 fraction digits.
 */
export function parseScaledDecimal(input: string | number): bigint {
  const raw = typeof input === 'number' ? String(input) : input;
  const trimmed = raw.trim();
  if (!trimmed) {
    throw new Error('Value is required.');
  }

  const match = DECIMAL_PATTERN.exec(trimmed);
  if (!match) {
    throw new Error('Enter a valid decimal number (up to 4 decimal places).');
  }

  const [, sign, intPartRaw, fracPartRaw = ''] = match;
  if (fracPartRaw.length > MAX_FRACTION_DIGITS) {
    throw new Error(`Value cannot have more than ${MAX_FRACTION_DIGITS} decimal places.`);
  }

  const normalizedInt = intPartRaw.replace(/^0+(?=\d)/, '');
  if (normalizedInt.length > MAX_INTEGER_DIGITS) {
    throw new Error(`Value exceeds maximum ${MAX_INTEGER_DIGITS} integer digits.`);
  }

  const paddedFrac = fracPartRaw.padEnd(MAX_FRACTION_DIGITS, '0');
  const magnitude = BigInt(normalizedInt) * SCALE + BigInt(paddedFrac);
  if (magnitude === 0n) {
    return 0n;
  }
  return sign === '-' ? -magnitude : magnitude;
}

/**
 * Safe variant returning null instead of throwing when input cannot be parsed as NUMERIC(19,4).
 */
export function tryParseScaledDecimal(input: string | number | null | undefined): bigint | null {
  if (input === null || input === undefined) {
    return null;
  }
  try {
    return parseScaledDecimal(input);
  } catch {
    return null;
  }
}

/**
 * Formats a scaled NUMERIC(19,4) BigInt into a canonical decimal string.
 */
export function formatScaledDecimal(
  scaled: bigint,
  options?: { minFractionDigits?: number; useGrouping?: boolean; locale?: string }
): string {
  const minFractionDigits = Math.max(0, Math.min(MAX_FRACTION_DIGITS, options?.minFractionDigits ?? 0));
  const isNegative = scaled < 0n;
  const abs = isNegative ? -scaled : scaled;

  const integerPart = (abs / SCALE).toString();
  const fractionRaw = (abs % SCALE).toString().padStart(MAX_FRACTION_DIGITS, '0');
  let fractionPart = fractionRaw.replace(/0+$/, '');
  if (fractionPart.length < minFractionDigits) {
    fractionPart = fractionPart.padEnd(minFractionDigits, '0');
  }

  const formattedInteger = options?.useGrouping
    ? formatGroupedInteger(integerPart, options?.locale)
    : integerPart;

  const prefix = isNegative && abs > 0n ? '-' : '';
  return fractionPart ? `${prefix}${formattedInteger}.${fractionPart}` : `${prefix}${formattedInteger}`;
}

function formatGroupedInteger(digits: string, locale = 'en-US'): string {
  try {
    return new Intl.NumberFormat(locale, { useGrouping: true, maximumFractionDigits: 0 }).format(BigInt(digits));
  } catch {
    return digits.replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  }
}

/**
 * Normalizes a valid decimal quantity string to canonical plain string form (no commas, trimmed zeros).
 */
export function normalizeDecimalString(input: string | number): string {
  return formatScaledDecimal(parseScaledDecimal(input), { minFractionDigits: 0, useGrouping: false });
}

/**
 * Compares two decimal quantities using exact BigInt fixed-point arithmetic.
 */
export function compareDecimals(a: string | number, b: string | number): -1 | 0 | 1 {
  const scaledA = parseScaledDecimal(a);
  const scaledB = parseScaledDecimal(b);
  if (scaledA < scaledB) return -1;
  if (scaledA > scaledB) return 1;
  return 0;
}

/**
 * Exact addition of two NUMERIC(19,4) quantities returning canonical plain string.
 */
export function addDecimals(a: string | number, b: string | number): string {
  return formatScaledDecimal(parseScaledDecimal(a) + parseScaledDecimal(b), { useGrouping: false });
}

/**
 * Exact subtraction (a - b) of two NUMERIC(19,4) quantities returning canonical plain string.
 */
export function subtractDecimals(a: string | number, b: string | number): string {
  return formatScaledDecimal(parseScaledDecimal(a) - parseScaledDecimal(b), { useGrouping: false });
}

/**
 * Computes quantity * unitPrice using exact BigInt scaled arithmetic, rounded half-up to 2 decimal places.
 */
export function multiplyDecimalByUnitPrice(quantity: string | number, unitPrice: string | number): string {
  const scaledQty = parseScaledDecimal(quantity);
  const scaledPrice = parseScaledDecimal(unitPrice);
  const productScale8 = scaledQty * scaledPrice; // 10^8 scale
  const divisor = 1_000_000n; // reduce 10^8 -> 10^2 (cents)
  const isNeg = productScale8 < 0n;
  const abs = isNeg ? -productScale8 : productScale8;
  const cents = (abs + divisor / 2n) / divisor;
  const integerPart = (cents / 100n).toString();
  const fracPart = (cents % 100n).toString().padStart(2, '0');
  const sign = isNeg && cents > 0n ? '-' : '';
  return `${sign}${integerPart}.${fracPart}`;
}

/**
 * Validates user decimal input for StockGuard quantity and delta fields.
 * Returns null if valid, or a descriptive validation message string.
 */
export function validateDecimalInput(value: string, options?: DecimalValidationOptions): string | null {
  const fieldLabel = options?.fieldName ?? 'Quantity';
  const allowFractional = options?.allowFractional ?? true;
  const allowNegative = options?.allowNegative ?? false;
  const allowZero = options?.allowZero ?? false;

  const trimmed = value.trim();
  if (!trimmed) {
    return `${fieldLabel} is required.`;
  }

  let scaled: bigint;
  try {
    scaled = parseScaledDecimal(trimmed);
  } catch (err: unknown) {
    return err instanceof Error ? err.message : `${fieldLabel} is invalid.`;
  }

  if (!allowNegative && scaled < 0n) {
    return `${fieldLabel} cannot be negative.`;
  }

  if (!allowZero && scaled === 0n) {
    return `${fieldLabel} must be ${allowNegative ? 'non-zero' : 'greater than zero'}.`;
  }

  if (!allowFractional && scaled % SCALE !== 0n) {
    return `Fractional quantities are not permitted for this SKU (${fieldLabel} must be a whole number).`;
  }

  return null;
}

/**
 * Formats an authoritative NUMERIC(19,4) quantity string with grouping separators and optional unit of measure.
 */
export function formatQuantity(
  value: string | number | null | undefined,
  baseUom?: string,
  options?: { locale?: string; fallback?: string }
): string {
  const fallback = options?.fallback ?? '0';
  if (value === null || value === undefined || String(value).trim() === '') {
    return baseUom ? `${fallback} ${baseUom}` : fallback;
  }
  const scaled = tryParseScaledDecimal(value);
  if (scaled === null) {
    const raw = String(value);
    return baseUom ? `${raw} ${baseUom}` : raw;
  }
  const formatted = formatScaledDecimal(scaled, { useGrouping: true, locale: options?.locale });
  return baseUom ? `${formatted} ${baseUom}` : formatted;
}

/**
 * Formats a monetary value using the organization's default currency (or order currency override).
 */
export function formatCurrency(
  amount: string | number | null | undefined,
  currencyCode = 'USD',
  locale = 'en-US'
): string {
  const safeCode = /^[A-Z]{3}$/.test((currencyCode || '').trim().toUpperCase())
    ? currencyCode.trim().toUpperCase()
    : 'USD';

  const numeric = typeof amount === 'string' ? Number(amount) : (amount ?? 0);
  if (!Number.isFinite(numeric)) {
    return `${safeCode} ${String(amount ?? '0.00')}`;
  }

  try {
    return new Intl.NumberFormat(locale, {
      style: 'currency',
      currency: safeCode,
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    }).format(numeric);
  } catch {
    return `${safeCode} ${numeric.toFixed(2)}`;
  }
}

/**
 * Formats an ISO-8601 timestamp using the organization's configured IANA timezone.
 */
export function formatOrgTimestamp(
  isoString: string | null | undefined,
  timezone = 'UTC',
  options?: { dateOnly?: boolean; timeOnly?: boolean; locale?: string }
): string {
  if (!isoString) return '—';
  const date = new Date(isoString);
  if (Number.isNaN(date.getTime())) {
    return isoString;
  }

  const locale = options?.locale ?? 'en-US';
  const targetTz = timezone?.trim() || 'UTC';

  const formatWithTz = (tz: string): string => {
    if (options?.dateOnly) {
      return new Intl.DateTimeFormat(locale, {
        timeZone: tz,
        year: 'numeric',
        month: 'short',
        day: '2-digit',
      }).format(date);
    }
    if (options?.timeOnly) {
      return new Intl.DateTimeFormat(locale, {
        timeZone: tz,
        hour: '2-digit',
        minute: '2-digit',
        hour12: false,
      }).format(date);
    }
    return new Intl.DateTimeFormat(locale, {
      timeZone: tz,
      year: 'numeric',
      month: 'short',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      hour12: false,
    }).format(date);
  };

  try {
    return formatWithTz(targetTz);
  } catch {
    return formatWithTz('UTC');
  }
}
