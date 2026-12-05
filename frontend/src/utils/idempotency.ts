import type { MutableRefObject } from 'react';
import { ApiError, createIdempotencyKey } from '../api/client';

/**
 * Ensures a stable Idempotency-Key exists on a ref for a logical submission attempt.
 */
export function ensureSubmissionKey(ref: MutableRefObject<string | null>): string {
  if (!ref.current) {
    ref.current = createIdempotencyKey();
  }
  return ref.current;
}

/**
 * Resets a submission ref so the next unrelated action or edited payload gets a fresh key.
 */
export function clearSubmissionKey(ref: MutableRefObject<string | null>): void {
  ref.current = null;
}

/**
 * Rotates an expired/conflicted idempotency key and returns an actionable error message.
 */
export function resolveMutationErrorMessage(
  err: unknown,
  keyRef: MutableRefObject<string | null>,
  fallbackMessage: string
): string {
  if (err instanceof ApiError) {
    if (err.status === 410 || err.payload?.code === 'IDEMPOTENCY_RECORD_EXPIRED') {
      keyRef.current = createIdempotencyKey();
      return 'The submission idempotency token expired. A fresh token has been prepared — please retry.';
    }
    if (err.status === 409 && err.payload?.code === 'IDEMPOTENCY_KEY_CONFLICT') {
      keyRef.current = createIdempotencyKey();
      return 'Submission payload conflicted with a prior idempotency token. A fresh token has been prepared — please retry.';
    }
    return err.message || fallbackMessage;
  }
  return err instanceof Error ? err.message : fallbackMessage;
}
