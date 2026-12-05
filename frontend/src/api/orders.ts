import { apiClient, createIdempotencyKey } from './client';
import type { CreateOrderRequest, Order, OrderDetail, OrderStatus } from '../types/order';
import type { Reservation } from '../types/reservation';

export async function getOrdersApi(
  status?: OrderStatus,
  limit: number = 50,
  signal?: AbortSignal
): Promise<Order[]> {
  const q = new URLSearchParams();
  if (status) q.append('status', status);
  q.append('limit', limit.toString());
  const qs = `?${q.toString()}`;
  return apiClient<Order[]>(`/api/orders${qs}`, { signal });
}

export const listOrdersApi = getOrdersApi;

export async function getOrderByIdApi(orderId: string): Promise<OrderDetail> {
  return apiClient<OrderDetail>(`/api/orders/${orderId}`);
}

export const getOrderApi = getOrderByIdApi;

export async function createOrderApi(
  data: CreateOrderRequest,
  idempotencyKey: string = createIdempotencyKey()
): Promise<Order> {
  return apiClient<Order>('/api/orders', {
    method: 'POST',
    body: JSON.stringify(data),
    idempotencyKey,
  });
}

export async function reserveOrderApi(
  orderId: string,
  idempotencyKey: string = createIdempotencyKey()
): Promise<Reservation> {
  return apiClient<Reservation>(`/api/orders/${orderId}/reserve`, {
    method: 'POST',
    idempotencyKey,
  });
}

export async function confirmOrderApi(
  orderId: string,
  idempotencyKey: string = createIdempotencyKey()
): Promise<Order> {
  return apiClient<Order>(`/api/orders/${orderId}/confirm`, {
    method: 'POST',
    idempotencyKey,
  });
}

export async function fulfillOrderApi(
  orderId: string,
  idempotencyKey: string = createIdempotencyKey()
): Promise<Order> {
  return apiClient<Order>(`/api/orders/${orderId}/fulfill`, {
    method: 'POST',
    idempotencyKey,
  });
}

export async function cancelOrderApi(
  orderId: string,
  idempotencyKey: string = createIdempotencyKey()
): Promise<Order> {
  return apiClient<Order>(`/api/orders/${orderId}/cancel`, {
    method: 'POST',
    idempotencyKey,
  });
}
