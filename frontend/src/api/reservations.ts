import { apiClient, createIdempotencyKey } from './client';
import type { Reservation } from '../types/reservation';
export { reserveOrderApi } from './orders';

export async function createReservationApi(
  orderId: string,
  idempotencyKey: string = createIdempotencyKey()
): Promise<Reservation> {
  return apiClient<Reservation>('/api/reservations', {
    method: 'POST',
    body: JSON.stringify({ orderId }),
    idempotencyKey,
  });
}

export async function releaseReservationApi(
  reservationId: string,
  idempotencyKey: string = createIdempotencyKey()
): Promise<Reservation> {
  return apiClient<Reservation>(`/api/reservations/${reservationId}/release`, {
    method: 'POST',
    idempotencyKey,
  });
}

export async function releaseOrderReservationApi(
  orderId: string,
  idempotencyKey: string = createIdempotencyKey()
): Promise<Reservation> {
  return apiClient<Reservation>(`/api/orders/${orderId}/release`, {
    method: 'POST',
    idempotencyKey,
  });
}

export async function getReservationByIdApi(reservationId: string): Promise<Reservation> {
  return apiClient<Reservation>(`/api/reservations/${reservationId}`);
}

export const getReservationApi = getReservationByIdApi;

export async function getReservationByOrderIdApi(orderId: string): Promise<Reservation> {
  return apiClient<Reservation>(`/api/orders/${orderId}/reservation`);
}
