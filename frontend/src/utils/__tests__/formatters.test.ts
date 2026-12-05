import { describe, it, expect } from 'vitest';
import {
  addDecimals,
  compareDecimals,
  formatCurrency,
  formatOrgTimestamp,
  formatQuantity,
  multiplyDecimalByUnitPrice,
  normalizeDecimalString,
  parseScaledDecimal,
  subtractDecimals,
  validateDecimalInput,
} from '../formatters';

describe('formatters decimal arithmetic and localization helpers', () => {
  it('parses and normalizes exact NUMERIC(19,4) values without floating-point drift', () => {
    expect(parseScaledDecimal('0.1')).toBe(1000n);
    expect(addDecimals('0.1', '0.2')).toBe('0.3');
    expect(subtractDecimals('10.0000', '2.375')).toBe('7.625');
    expect(normalizeDecimalString('00125.5000')).toBe('125.5');
    expect(compareDecimals('10.2500', '10.25')).toBe(0);
    expect(compareDecimals('10.2501', '10.25')).toBe(1);
    expect(compareDecimals('-5.5', '0')).toBe(-1);
  });

  it('computes exact monetary subtotals via BigInt scaling', () => {
    expect(multiplyDecimalByUnitPrice('1.5', '19.99')).toBe('29.99');
    expect(multiplyDecimalByUnitPrice('2.250', '40.00')).toBe('90.00');
    expect(multiplyDecimalByUnitPrice('0.3333', '3.00')).toBe('1.00');
  });

  it('validates whole-number constraints and scale bounds cleanly', () => {
    expect(validateDecimalInput('12', { allowFractional: false })).toBeNull();
    expect(validateDecimalInput('12.0000', { allowFractional: false })).toBeNull();
    expect(validateDecimalInput('12.5', { allowFractional: false })).toMatch(/Whole number/i);
    expect(validateDecimalInput('0', { allowZero: false })).toMatch(/greater than zero/i);
    expect(validateDecimalInput('-5', { allowNegative: false })).toMatch(/cannot be negative/i);
    expect(validateDecimalInput('-5.25', { allowNegative: true, allowFractional: true })).toBeNull();
    expect(validateDecimalInput('1.12345')).toMatch(/4 decimal places/i);
    expect(validateDecimalInput('1e4')).toMatch(/valid decimal/i);
  });

  it('formats quantities with grouping and base UOM cleanly', () => {
    expect(formatQuantity('1500.2500', 'KG')).toBe('1,500.25 KG');
    expect(formatQuantity('1200.0000')).toBe('1,200');
    expect(formatQuantity('-3.5', 'L')).toBe('-3.5 L');
  });

  it('formats currencies and timestamps deterministically in UTC and Asia/Kolkata', () => {
    const inrFormatted = formatCurrency('1234.50', 'INR', 'en-IN');
    expect(inrFormatted).toContain('1,234.50');
    expect(formatCurrency('99.5', 'USD', 'en-US')).toBe('$99.50');

    const sampleIso = '2026-06-15T10:30:00Z';
    const utcStr = formatOrgTimestamp(sampleIso, 'UTC', { locale: 'en-US' });
    const kolkataStr = formatOrgTimestamp(sampleIso, 'Asia/Kolkata', { locale: 'en-US' });
    expect(utcStr).toContain('10:30:00');
    expect(kolkataStr).toContain('16:00:00');
  });
});
