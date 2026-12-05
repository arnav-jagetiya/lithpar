import type { MutableRefObject } from 'react';
import { ApiError, createIdempotencyKey } from '../api/client';

export interface PayloadBoundKeyEntry {
  signature: string;
  key: string;
}

export interface ExpiredIdempotencyResource {
  resourceType?: string;
  resourceId?: string;
  routePath: string | null;
}

export interface MutationErrorResolution {
  message: string;
  expiredResource: ExpiredIdempotencyResource | null;
}

function canonicalizeValue(value: unknown): unknown {
  if (Array.isArray(value)) {
    return value.map(canonicalizeValue);
  }
  if (value !== null && typeof value === 'object') {
    const entries = Object.entries(value as Record<string, unknown>)
      .filter(([, v]) => v !== undefined)
      .sort(([a], [b]) => a.localeCompare(b));
    const sorted: Record<string, unknown> = {};
    for (const [k, v] of entries) {
      sorted[k] = canonicalizeValue(v);
    }
    return sorted;
  }
  return value;
}

function buildCanonicalSignature(actionScope: string, payload: unknown): string {
  return `${actionScope}:${JSON.stringify(canonicalizeValue(payload ?? null))}`;
}

/**
 * Resolves a payload-bound Idempotency-Key.
 * Reuses the exact same key when retrying an identical payload, and mints a fresh
 * key automatically whenever any request field or action scope changes.
 */
export function resolvePayloadBoundKey(
  ref: MutableRefObject<PayloadBoundKeyEntry | null>,
  actionScope: string,
  payload: unknown
): string {
  const signature = buildCanonicalSignature(actionScope, payload);
  if (ref.current && ref.current.signature === signature) {
    return ref.current.key;
  }
  const key = createIdempotencyKey();
  ref.current = { signature, key };
  return key;
}

/**
 * Clears the stored payload-bound key after successful completion or modal reopen.
 */
export function resetPayloadBoundKey(ref: MutableRefObject<PayloadBoundKeyEntry | null>): void {
  ref.current = null;
}

export function resolveExpiredResourcePath(resourceType?: string): string | null {
  const normalized = (resourceType || '').trim().toUpperCase();
  switch (normalized) {
    case 'ORDER':
      return '/app/orders';
    case 'RESERVATION':
      return '/app/reservations';
    case 'TRANSFER':
      return '/app/transfers';
    case 'INVENTORY':
    case 'INVENTORY_TRANSACTION':
    case 'INVENTORY_BALANCE':
      return '/app/inventory';
    case 'DISCREPANCY':
    case 'RECONCILIATION':
      return '/app/reconciliation';
    case 'PRODUCT':
      return '/app/products';
    case 'WAREHOUSE':
      return '/app/warehouses';
    default:
      return null;
  }
}

/**
 * Maps mutation errors with idempotency key rotation and structured 410 resource-recovery metadata.
 */
export function resolveMutationError(
  err: unknown,
  keyRef: MutableRefObject<PayloadBoundKeyEntry | null>,
  fallbackMessage: string
): MutationErrorResolution {
  if (err instanceof ApiError) {
    if (err.status === 410 || err.payload?.code === 'IDEMPOTENCY_RECORD_EXPIRED') {
      resetPayloadBoundKey(keyRef);
      const resourceType = err.payload?.resourceType;
      const resourceId = err.payload?.resourceId;
      const resourceLabel = resourceType && resourceId
        ? `${resourceType} (${resourceId})`
        : resourceId || resourceType || 'prior committed record';
      return {
        message: `Previous submission expired from 7-day replay cache (${resourceLabel}). Inspect the existing record before submitting a new request.`,
        expiredResource: {
          resourceType,
          resourceId,
          routePath: resolveExpiredResourcePath(resourceType),
        },
      };
    }
    if (err.status === 409 && err.payload?.code === 'IDEMPOTENCY_KEY_CONFLICT') {
      resetPayloadBoundKey(keyRef);
      return {
        message: 'Submission key conflicted with an earlier payload. A fresh idempotency key has been prepared — please retry.',
        expiredResource: null,
      };
    }
    return {
      message: err.message || fallbackMessage,
      expiredResource: null,
    };
  }
  return {
    message: err instanceof Error ? err.message : fallbackMessage,
    expiredResource: null,
  };
}
