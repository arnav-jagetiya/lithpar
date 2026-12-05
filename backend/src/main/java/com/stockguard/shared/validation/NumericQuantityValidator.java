package com.stockguard.shared.validation;

import com.stockguard.order.domain.MonetaryValidator;
import com.stockguard.shared.exception.InvalidOperationException;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Authoritative pre-database validator for fixed-precision {@code NUMERIC(19,4)} quantities
 * per ADR-015. Reuses scale and range constants from {@link MonetaryValidator}.
 * <p>
 * Rejects excess fractional precision (> 4 non-zero decimal digits) without silent rounding,
 * rejects > 15 integer digits, and enforces whole-number constraints for discrete SKUs.
 */
public final class NumericQuantityValidator {

    public static final BigDecimal MAX_QUANTITY = MonetaryValidator.MAX_NUMERIC_19_4;
    public static final int MAX_SCALE = MonetaryValidator.MAX_SCALE;
    public static final int MAX_INTEGER_DIGITS = MonetaryValidator.MAX_INTEGER_DIGITS;

    private NumericQuantityValidator() {
    }

    /**
     * Validates a strictly positive quantity (> 0) respecting the product fractional policy.
     */
    public static BigDecimal validatePositive(BigDecimal value, String fieldName, boolean allowFractional) {
        BigDecimal normalized = validateBoundsAndScale(value, fieldName, allowFractional);
        if (normalized.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidOperationException(fieldName + " must be strictly positive: " + value);
        }
        return normalized;
    }

    /**
     * Validates a non-negative quantity (>= 0) respecting the product fractional policy.
     */
    public static BigDecimal validateNonNegative(BigDecimal value, String fieldName, boolean allowFractional) {
        BigDecimal normalized = validateBoundsAndScale(value, fieldName, allowFractional);
        if (normalized.compareTo(BigDecimal.ZERO) < 0) {
            throw new InvalidOperationException(fieldName + " must not be negative: " + value);
        }
        return normalized;
    }

    /**
     * Validates a non-zero signed quantity delta (!= 0) respecting the product fractional policy.
     */
    public static BigDecimal validateNonZeroDelta(BigDecimal value, String fieldName, boolean allowFractional) {
        BigDecimal normalized = validateBoundsAndScale(value, fieldName, allowFractional);
        if (normalized.compareTo(BigDecimal.ZERO) == 0) {
            throw new InvalidOperationException(fieldName + " delta must not be zero");
        }
        return normalized;
    }

    /**
     * Canonicalizes a decimal scalar by collapsing zero variants (-0.0, 0.0000) to {@code 0}
     * and stripping unnecessary trailing fractional zeros while avoiding negative scientific scales.
     */
    public static BigDecimal normalize(BigDecimal value) {
        if (value == null) {
            return null;
        }
        if (value.compareTo(BigDecimal.ZERO) == 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0, RoundingMode.UNNECESSARY) : stripped;
    }

    /**
     * Formats a normalized quantity as a canonical plain string without scientific notation
     * or trailing fractional zeros (e.g., {@code 12.5000 -> "12.5"}, {@code -0.0 -> "0"}).
     */
    public static String toPlainString(BigDecimal value) {
        BigDecimal normalized = normalize(value);
        return normalized == null ? null : normalized.toPlainString();
    }

    private static BigDecimal validateBoundsAndScale(BigDecimal value, String fieldName, boolean allowFractional) {
        if (value == null) {
            throw new InvalidOperationException(fieldName + " must not be null");
        }

        BigDecimal normalized = normalize(value);

        if (normalized.scale() > MAX_SCALE) {
            throw new InvalidOperationException(
                    fieldName + " fractional scale must not exceed " + MAX_SCALE + " decimal places (no silent rounding allowed): " + value
            );
        }

        if (!allowFractional && normalized.scale() > 0) {
            throw new InvalidOperationException(
                    fieldName + " does not permit fractional quantities for a discrete unit of measure: " + value
            );
        }

        BigDecimal absValue = normalized.abs();
        BigDecimal integerPart = absValue.setScale(0, RoundingMode.DOWN);
        if (integerPart.compareTo(BigDecimal.ZERO) > 0) {
            int integerDigits = integerPart.toBigInteger().toString().length();
            if (integerDigits > MAX_INTEGER_DIGITS) {
                throw new InvalidOperationException(
                        fieldName + " integer digits must not exceed " + MAX_INTEGER_DIGITS + ": " + value
                );
            }
        }

        if (absValue.compareTo(MAX_QUANTITY) > 0) {
            throw new InvalidOperationException(
                    fieldName + " exceeds maximum NUMERIC(19,4) magnitude (" + MAX_QUANTITY.toPlainString() + "): " + value
            );
        }

        return normalized;
    }
}
