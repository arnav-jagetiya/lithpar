export type OrderStatus = 'PENDING' | 'CONFIRMED' | 'FULFILLED' | 'CANCELLED' | 'EXPIRED';

export interface OrderItem {
  id: string;
  orderId?: string;
  lineNumber?: number;
  productId: string;
  skuSnapshot: string;
  nameSnapshot: string;
  uomSnapshot?: string;
  quantity: string;
  unitPrice: number | string;
  createdAt?: string;
}

export interface Order {
  id: string;
  organizationId: string;
  orderNumber: string;
  customerReference?: string | null;
  externalOrderReference?: string | null;
  status: OrderStatus;
  currency: string;
  totalAmount: number | string;
  itemCount?: number;
  createdAt: string;
  updatedAt: string;
}

export interface OrderDetail extends Order {
  items: OrderItem[];
  actorUserId?: string | null;
}

export interface OrderItemRequest {
  productId: string;
  quantity: string;
  unitPrice: number | string;
}

export interface CreateOrderRequest {
  customerReference?: string;
  externalOrderReference?: string;
  currency?: string;
  items: OrderItemRequest[];
}
