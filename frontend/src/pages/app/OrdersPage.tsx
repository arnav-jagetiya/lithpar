import React, { useEffect, useState, useCallback, useRef } from 'react';
import { useAuth } from '../../context/AuthContext';
import { useToast } from '../../context/ToastContext';
import { isAbortError } from '../../api/client';
import {
  listOrdersApi,
  getOrderApi,
  createOrderApi,
  confirmOrderApi,
  fulfillOrderApi,
  cancelOrderApi,
} from '../../api/orders';
import {
  getReservationByOrderIdApi,
  releaseOrderReservationApi,
  reserveOrderApi,
} from '../../api/reservations';
import { listProductsApi } from '../../api/products';
import type { Order, OrderDetail, OrderItemRequest, OrderStatus } from '../../types/order';
import type { Product } from '../../types/product';
import type { Reservation } from '../../types/reservation';
import {
  addDecimals,
  formatCurrency,
  formatOrgTimestamp,
  formatQuantity,
  multiplyDecimalByUnitPrice,
  normalizeDecimalString,
  validateDecimalInput,
} from '../../utils/formatters';
import {
  resetPayloadBoundKey,
  resolveMutationError,
  resolvePayloadBoundKey,
  type ExpiredIdempotencyResource,
  type PayloadBoundKeyEntry,
} from '../../utils/idempotency';
import { Button } from '../../components/common/Button';
import { Input } from '../../components/common/Input';
import { Select } from '../../components/common/Select';
import { Modal } from '../../components/common/Modal';
import { Badge } from '../../components/common/Badge';
import { IdempotencyExpiredBanner } from '../../components/common/IdempotencyExpiredBanner';
import { Table, TableHead, TableHeader, TableBody, TableRow, TableCell } from '../../components/common/Table';
import { TableSkeleton } from '../../components/common/Skeleton';
import { ConfirmDialog } from '../../components/common/ConfirmDialog';
import { EmptyState } from '../../components/common/EmptyState';
import {
  ShoppingCart,
  Plus,
  Trash2,
  XCircle,
  Eye,
  Search,
  X,
  RotateCcw,
} from 'lucide-react';

export const OrdersPage: React.FC = () => {
  const { hasPermission, currentOrg } = useAuth();
  const toast = useToast();
  const canCreate = hasPermission('order:create');
  const canReserve = hasPermission('reservation:create');
  const canRelease = hasPermission('reservation:release');
  const canConfirm = hasPermission('order:confirm');
  const canFulfill = hasPermission('order:fulfill');
  const canCancel = hasPermission('order:cancel');

  const [orders, setOrders] = useState<Order[]>([]);
  const [selectedStatus, setSelectedStatus] = useState<string>('');
  const [searchQuery, setSearchQuery] = useState<string>('');
  const [products, setProducts] = useState<Product[]>([]);
  const [isLoading, setIsLoading] = useState(true);

  // Modals
  const [isCreateOpen, setIsCreateOpen] = useState(false);
  const [inspectOrder, setInspectOrder] = useState<OrderDetail | null>(null);
  const [inspectReservation, setInspectReservation] = useState<Reservation | null>(null);
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);
  const [createExpiredResource, setCreateExpiredResource] = useState<ExpiredIdempotencyResource | null>(null);
  const [transitionExpiredBanner, setTransitionExpiredBanner] = useState<{
    message: string;
    expired: ExpiredIdempotencyResource;
  } | null>(null);
  const createKeyRef = useRef<PayloadBoundKeyEntry | null>(null);
  const transitionKeyRef = useRef<PayloadBoundKeyEntry | null>(null);

  // Cancel Confirmation
  const [orderToCancel, setOrderToCancel] = useState<string | null>(null);
  const [isCancelling, setIsCancelling] = useState(false);

  // Create form state
  const [customerRef, setCustomerRef] = useState('');
  const [currency, setCurrency] = useState(currentOrg?.defaultCurrency || 'USD');
  const [items, setItems] = useState<OrderItemRequest[]>([]);

  const activeProducts = products.filter((p) => p.active !== false);

  const computeLineSubtotal = (qty: string, price: string | number): string | null => {
    try {
      return multiplyDecimalByUnitPrice(qty, price);
    } catch {
      return null;
    }
  };

  const computeOrderTotal = (): string | null => {
    if (items.length === 0) return null;
    let total = '0';
    for (const item of items) {
      const lineTotal = computeLineSubtotal(String(item.quantity), item.unitPrice);
      if (lineTotal === null) return null;
      total = addDecimals(total, lineTotal);
    }
    return total;
  };

  const fetchOrders = useCallback(async (signal?: AbortSignal) => {
    try {
      const [orderList, prodList] = await Promise.all([
        listOrdersApi((selectedStatus as OrderStatus) || undefined, 50, signal),
        listProductsApi(undefined, false, signal),
      ]);
      if (!signal?.aborted) {
        setOrders(orderList);
        setProducts(prodList);
        const usableProducts = prodList.filter((p) => p.active !== false);
        setItems((prev) =>
          prev.length === 0 && usableProducts.length > 0
            ? [{ productId: usableProducts[0].id, quantity: '1', unitPrice: '10.00' }]
            : prev
        );
      }
    } catch (err: unknown) {
      if (isAbortError(err)) return;
      if (!signal?.aborted && err instanceof Error) {
        toast.error(err.message);
      }
    } finally {
      if (!signal?.aborted) {
        setIsLoading(false);
      }
    }
  }, [selectedStatus, toast]);

  useEffect(() => {
    const controller = new AbortController();
    const run = async () => {
      try {
        await fetchOrders(controller.signal);
      } catch (err: unknown) {
        if (isAbortError(err)) return;
      }
    };
    void run();
    return () => {
      controller.abort();
    };
  }, [fetchOrders]);

  const handleCreateOrder = async (e: React.FormEvent) => {
    e.preventDefault();
    if (items.length === 0) {
      setActionError('At least one line item is required.');
      return;
    }

    const normalizedItems: OrderItemRequest[] = [];
    for (let i = 0; i < items.length; i++) {
      const it = items[i];
      const prod = products.find((p) => p.id === it.productId);
      const qtyErr = validateDecimalInput(String(it.quantity), {
        allowFractional: prod?.allowFractional ?? true,
        allowNegative: false,
        allowZero: false,
        fieldName: `Line ${i + 1} (${prod?.sku || 'SKU'}) quantity`,
      });
      if (qtyErr) {
        setActionError(qtyErr);
        return;
      }
      const priceErr = validateDecimalInput(String(it.unitPrice), {
        allowFractional: true,
        allowNegative: false,
        allowZero: true,
        fieldName: `Line ${i + 1} unit price`,
      });
      if (priceErr) {
        setActionError(priceErr);
        return;
      }
      normalizedItems.push({
        productId: it.productId,
        quantity: normalizeDecimalString(String(it.quantity)),
        unitPrice: normalizeDecimalString(String(it.unitPrice)),
      });
    }

    const requestPayload = {
      customerReference: customerRef.trim() || undefined,
      currency: (currency.trim() || currentOrg?.defaultCurrency || 'USD').toUpperCase(),
      items: normalizedItems,
    };

    setActionError(null);
    setCreateExpiredResource(null);
    setIsSubmitting(true);
    try {
      await createOrderApi(
        requestPayload,
        resolvePayloadBoundKey(createKeyRef, 'order:create', requestPayload)
      );
      resetPayloadBoundKey(createKeyRef);
      setIsCreateOpen(false);
      setCustomerRef('');
      toast.success('Order created successfully.');
      setIsLoading(true);
      await fetchOrders();
    } catch (err: unknown) {
      const resolved = resolveMutationError(err, createKeyRef, 'Failed to create order.');
      setActionError(resolved.message);
      setCreateExpiredResource(resolved.expiredResource);
    } finally {
      setIsSubmitting(false);
    }
  };

  const handleInspect = async (id: string) => {
    try {
      const [detail, res] = await Promise.all([
        getOrderApi(id),
        getReservationByOrderIdApi(id).catch(() => null),
      ]);
      setInspectOrder(detail);
      setInspectReservation(res);
    } catch (err: unknown) {
      if (err instanceof Error) toast.error(err.message);
    }
  };

  const handleTransitionError = (prefix: string, err: unknown, fallback: string) => {
    const resolved = resolveMutationError(err, transitionKeyRef, fallback);
    if (resolved.expiredResource) {
      setTransitionExpiredBanner({ message: resolved.message, expired: resolved.expiredResource });
    }
    toast.error(`${prefix}: ${resolved.message}`);
  };

  const handleReserve = async (orderId: string) => {
    setActionError(null);
    setTransitionExpiredBanner(null);
    try {
      await reserveOrderApi(orderId, resolvePayloadBoundKey(transitionKeyRef, 'order:reserve', { orderId }));
      resetPayloadBoundKey(transitionKeyRef);
      toast.success('Stock reserved for order.');
      setIsLoading(true);
      await fetchOrders();
      if (inspectOrder?.id === orderId) void handleInspect(orderId);
    } catch (err: unknown) {
      handleTransitionError('Reservation failed', err, 'Reservation error');
    }
  };

  const handleReleaseReservation = async (orderId: string) => {
    setTransitionExpiredBanner(null);
    try {
      await releaseOrderReservationApi(
        orderId,
        resolvePayloadBoundKey(transitionKeyRef, 'order:release-reservation', { orderId })
      );
      resetPayloadBoundKey(transitionKeyRef);
      toast.success('Reservation released back to available stock.');
      setIsLoading(true);
      await fetchOrders();
      if (inspectOrder?.id === orderId) void handleInspect(orderId);
    } catch (err: unknown) {
      handleTransitionError('Release failed', err, 'Release error');
    }
  };

  const handleConfirm = async (orderId: string) => {
    setTransitionExpiredBanner(null);
    try {
      await confirmOrderApi(orderId, resolvePayloadBoundKey(transitionKeyRef, 'order:confirm', { orderId }));
      resetPayloadBoundKey(transitionKeyRef);
      toast.success('Order confirmed.');
      setIsLoading(true);
      await fetchOrders();
      if (inspectOrder?.id === orderId) void handleInspect(orderId);
    } catch (err: unknown) {
      handleTransitionError('Confirmation failed', err, 'Confirmation error');
    }
  };

  const handleFulfill = async (orderId: string) => {
    setTransitionExpiredBanner(null);
    try {
      await fulfillOrderApi(orderId, resolvePayloadBoundKey(transitionKeyRef, 'order:fulfill', { orderId }));
      resetPayloadBoundKey(transitionKeyRef);
      toast.success('Order fulfilled and inventory ledger deducted.');
      setIsLoading(true);
      await fetchOrders();
      if (inspectOrder?.id === orderId) void handleInspect(orderId);
    } catch (err: unknown) {
      handleTransitionError('Fulfillment failed', err, 'Fulfillment error');
    }
  };

  const confirmCancelOrder = async () => {
    if (!orderToCancel) return;
    setTransitionExpiredBanner(null);
    setIsCancelling(true);
    try {
      await cancelOrderApi(orderToCancel, resolvePayloadBoundKey(transitionKeyRef, 'order:cancel', { orderId: orderToCancel }));
      resetPayloadBoundKey(transitionKeyRef);
      toast.success('Order cancelled and reserved stock released.');
      setIsLoading(true);
      await fetchOrders();
      if (inspectOrder?.id === orderToCancel) void handleInspect(orderToCancel);
      setOrderToCancel(null);
    } catch (err: unknown) {
      handleTransitionError('Cancel failed', err, 'Cancellation error');
    } finally {
      setIsCancelling(false);
    }
  };

  const addItemRow = () => {
    if (activeProducts.length === 0) return;
    setItems((prev) => [
      ...prev,
      { productId: activeProducts[0].id, quantity: '1', unitPrice: '10.00' },
    ]);
  };

  const removeItemRow = (index: number) => {
    setItems((prev) => prev.filter((_, i) => i !== index));
  };

  const updateItem = (index: number, field: keyof OrderItemRequest, val: string | number) => {
    setItems((prev) => {
      const copy = [...prev];
      copy[index] = { ...copy[index], [field]: val };
      return copy;
    });
  };

  const getStatusBadge = (status: OrderStatus) => {
    switch (status) {
      case 'PENDING':
        return <Badge variant="warning">PENDING</Badge>;
      case 'CONFIRMED':
        return <Badge variant="info">CONFIRMED</Badge>;
      case 'FULFILLED':
        return <Badge variant="success">FULFILLED</Badge>;
      case 'CANCELLED':
        return <Badge variant="neutral">CANCELLED</Badge>;
      case 'EXPIRED':
        return <Badge variant="error">EXPIRED</Badge>;
      default:
        return <Badge>{status}</Badge>;
    }
  };

  const filteredOrders = orders.filter((o) => {
    if (!searchQuery.trim()) return true;
    const q = searchQuery.toLowerCase().trim();
    const matchesNumber = o.orderNumber.toLowerCase().includes(q);
    const matchesRef = Boolean(o.customerReference && o.customerReference.toLowerCase().includes(q));
    const matchesId = o.id.toLowerCase().includes(q);
    return matchesNumber || matchesRef || matchesId;
  });

  return (
    <div className="space-y-6">
      {/* Header */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4">
        <div>
          <h1 className="text-xl sm:text-2xl font-bold text-[#18231D] dark:text-[#EEF3EA] tracking-tight">Order Pipeline</h1>
          <p className="text-xs text-[#657369] dark:text-[#9AA99E] mt-1">
            Create customer orders, allocate priority warehouse reservations, and fulfill shipments.
          </p>
        </div>

        {canCreate && (
          <Button
            onClick={() => {
              setActionError(null);
              setCreateExpiredResource(null);
              resetPayloadBoundKey(createKeyRef);
              setCurrency(currentOrg?.defaultCurrency || 'USD');
              setIsCreateOpen(true);
            }}
            icon={<Plus className="w-4 h-4" />}
          >
            Create Order
          </Button>
        )}
      </div>

      {transitionExpiredBanner && (
        <IdempotencyExpiredBanner
          expired={transitionExpiredBanner.expired}
          message={transitionExpiredBanner.message}
          onDismiss={() => setTransitionExpiredBanner(null)}
        />
      )}

      {/* Filter */}
      <div className="space-y-3 bg-white dark:bg-[#111A17] p-3.5 rounded-xl border border-[#D9E1D7] dark:border-[#26362E] shadow-sm">
        <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
          <div>
            <label htmlFor="order-search" className="block text-xs font-semibold text-[#18231D] dark:text-[#EEF3EA] mb-1.5">
              Search Orders
            </label>
            <div className="relative">
              <Search className="w-4 h-4 text-[#8A988E] dark:text-[#6C7D71] absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none" />
              <input
                id="order-search"
                type="text"
                placeholder="Search by order number or customer ref..."
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                className="w-full bg-[#F9FAF7] dark:bg-[#16221E] text-xs text-[#18231D] dark:text-[#EEF3EA] caret-[#18231D] dark:caret-[#EEF3EA] rounded-lg pl-9 pr-8 py-2 border border-[#D9E1D7] dark:border-[#26362E] outline-none focus:border-[#456B1F] dark:focus:border-[#C6F36B] focus:ring-2 focus:ring-[#456B1F]/20 dark:focus:ring-[#C6F36B]/20 transition-colors"
              />
              {searchQuery && (
                <button
                  type="button"
                  onClick={() => setSearchQuery('')}
                  className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[#8A988E] hover:text-[#18231D] dark:hover:text-[#EEF3EA] p-0.5 rounded cursor-pointer"
                >
                  <X className="w-3.5 h-3.5" />
                </button>
              )}
            </div>
          </div>

          <Select
            label="Filter by Status"
            value={selectedStatus}
            onChange={(e) => {
              setIsLoading(true);
              setSelectedStatus(e.target.value);
            }}
            options={[
              { value: '', label: 'All Lifecycle States' },
              { value: 'PENDING', label: 'Pending' },
              { value: 'CONFIRMED', label: 'Confirmed' },
              { value: 'FULFILLED', label: 'Fulfilled' },
              { value: 'CANCELLED', label: 'Cancelled' },
              { value: 'EXPIRED', label: 'Expired' },
            ]}
          />
        </div>

        <div className="flex items-center justify-between pt-2 border-t border-[#D9E1D7] dark:border-[#26362E] text-xs">
          <span className="text-[#657369] dark:text-[#9AA99E] font-mono">
            Showing {filteredOrders.length} of {orders.length} order(s)
          </span>
          {(selectedStatus || searchQuery) && (
            <button
              type="button"
              onClick={() => {
                setIsLoading(true);
                setSelectedStatus('');
                setSearchQuery('');
              }}
              className="inline-flex items-center gap-1 text-[#456B1F] dark:text-[#C6F36B] hover:underline font-medium cursor-pointer"
            >
              <RotateCcw className="w-3 h-3" />
              Reset Order Filters
            </button>
          )}
        </div>
      </div>

      {/* Table */}
      {isLoading ? (
        <TableSkeleton rows={5} cols={6} />
      ) : filteredOrders.length === 0 ? (
        <EmptyState
          icon={<ShoppingCart className="w-8 h-8 text-[#456B1F] dark:text-[#C6F36B]" />}
          title="No Orders Found"
          description={selectedStatus || searchQuery ? "No orders matched your active filter criteria." : "No customer orders placed yet."}
          actionLabel={canCreate && !selectedStatus && !searchQuery ? 'Create New Order' : undefined}
          onAction={() => setIsCreateOpen(true)}
        />
      ) : (
        <Table>
          <TableHead>
            <tr>
              <TableHeader>Order Number</TableHeader>
              <TableHeader>Customer Ref</TableHeader>
              <TableHeader>Total Amount</TableHeader>
              <TableHeader>Status</TableHeader>
              <TableHeader>Created</TableHeader>
              <TableHeader className="text-right">Actions</TableHeader>
            </tr>
          </TableHead>
          <TableBody>
            {filteredOrders.map((o) => (
              <TableRow key={o.id}>
                <TableCell className="font-mono font-semibold text-[#147C68] dark:text-[#6CD8C0]">
                  {o.orderNumber}
                </TableCell>
                <TableCell className="text-[#18231D] dark:text-[#EEF3EA]">
                  {o.customerReference || '—'}
                </TableCell>
                <TableCell className="font-mono font-bold text-[#18231D] dark:text-[#EEF3EA]">
                  {formatCurrency(o.totalAmount, o.currency)}
                </TableCell>
                <TableCell>{getStatusBadge(o.status)}</TableCell>
                <TableCell className="font-mono text-[#8A988E] dark:text-[#6C7D71] text-[11px]">
                  {formatOrgTimestamp(o.createdAt, currentOrg?.timezone)}
                </TableCell>
                <TableCell className="text-right">
                  <div className="flex items-center justify-end gap-1.5">
                    <button
                      onClick={() => handleInspect(o.id)}
                      className="p-1.5 text-[#657369] hover:text-[#18231D] dark:hover:text-[#EEF3EA] rounded-lg hover:bg-[#E9EEE6] dark:hover:bg-[#1B2922] transition-colors cursor-pointer"
                      title="Inspect Items"
                    >
                      <Eye className="w-4 h-4" />
                    </button>

                    {o.status === 'PENDING' && (
                      <>
                        {canReserve && (
                          <button
                            onClick={() => handleReserve(o.id)}
                            className="px-2 py-1 text-xs font-semibold text-[#147C68] dark:text-[#6CD8C0] bg-[#147C68]/10 hover:bg-[#147C68]/20 rounded-md border border-[#147C68]/30 transition-colors cursor-pointer"
                            title="Reserve inventory"
                          >
                            Reserve
                          </button>
                        )}

                        {canConfirm && (
                          <button
                            onClick={() => handleConfirm(o.id)}
                            className="px-2 py-1 text-xs font-semibold text-[#456B1F] dark:text-[#C6F36B] bg-[#456B1F]/10 hover:bg-[#456B1F]/20 rounded-md border border-[#456B1F]/30 transition-colors cursor-pointer"
                            title="Confirm order"
                          >
                            Confirm
                          </button>
                        )}
                      </>
                    )}

                    {o.status === 'CONFIRMED' && canFulfill && (
                      <button
                        onClick={() => handleFulfill(o.id)}
                        className="px-2 py-1 text-xs font-semibold text-[#456B1F] dark:text-[#C6F36B] bg-[#456B1F]/10 hover:bg-[#456B1F]/20 rounded-md border border-[#456B1F]/30 transition-colors cursor-pointer"
                        title="Fulfill order"
                      >
                        Fulfill
                      </button>
                    )}

                    {o.status !== 'FULFILLED' && o.status !== 'CANCELLED' && o.status !== 'EXPIRED' && canCancel && (
                      <button
                        onClick={() => setOrderToCancel(o.id)}
                        className="p-1.5 text-[#8A988E] hover:text-rose-600 dark:hover:text-rose-400 rounded-lg hover:bg-rose-50 dark:hover:bg-rose-500/10 transition-colors cursor-pointer"
                        title="Cancel Order"
                      >
                        <XCircle className="w-4 h-4" />
                      </button>
                    )}
                  </div>
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}

      {/* Create Modal */}
      <Modal
        isOpen={isCreateOpen}
        onClose={() => setIsCreateOpen(false)}
        title="Create Customer Order"
        description="Add a new customer order with line items."
        maxWidth="xl"
      >
        <form onSubmit={handleCreateOrder} className="space-y-4">
          <IdempotencyExpiredBanner
            expired={createExpiredResource}
            message={actionError}
            onDismiss={() => setCreateExpiredResource(null)}
          />
          {actionError && !createExpiredResource && (
            <div className="p-2.5 rounded-lg bg-rose-500/10 border border-rose-500/30 text-rose-600 dark:text-rose-400 text-xs">
              {actionError}
            </div>
          )}

          <div className="grid grid-cols-2 gap-3">
            <Input
              label="Customer Reference"
              placeholder="e.g. CUST-PO-7782"
              value={customerRef}
              onChange={(e) => setCustomerRef(e.target.value)}
            />
            <Input
              label="Currency"
              value={currency}
              onChange={(e) => setCurrency(e.target.value.toUpperCase())}
              required
            />
          </div>

          <div className="space-y-2 pt-2">
            <div className="flex items-center justify-between">
              <span className="text-xs font-semibold text-[#18231D] dark:text-[#EEF3EA]">Order Items</span>
              <button
                type="button"
                onClick={addItemRow}
                className="text-xs text-[#147C68] dark:text-[#6CD8C0] hover:underline flex items-center gap-1 cursor-pointer"
              >
                <Plus className="w-3.5 h-3.5" /> Add Line Item
              </button>
            </div>

            <div className="space-y-2.5 max-h-56 overflow-y-auto pr-1">
              {items.map((it, idx) => {
                const selectedProd = activeProducts.find((p) => p.id === it.productId) || products.find((p) => p.id === it.productId);
                const lineSubtotal = computeLineSubtotal(String(it.quantity), it.unitPrice);
                return (
                  <div key={idx} className="flex flex-wrap sm:flex-nowrap items-center gap-2 p-2.5 rounded-xl bg-[#E9EEE6]/50 dark:bg-[#1B2922]/50 border border-[#D9E1D7] dark:border-[#26362E]">
                    <div className="flex-1 min-w-[180px]">
                      <Select
                        aria-label={`Order product line ${idx + 1}`}
                        value={it.productId}
                        onChange={(e) => updateItem(idx, 'productId', e.target.value)}
                        options={activeProducts.map((p) => ({
                          value: p.id,
                          label: `${p.sku} — ${p.name} (${p.baseUom || 'UNIT'})`,
                        }))}
                      />
                    </div>
                    <div className="w-24">
                      <Input
                        aria-label={`Order quantity line ${idx + 1}`}
                        type="text"
                        inputMode="decimal"
                        placeholder={selectedProd?.allowFractional === false ? 'Whole number' : '0.0000'}
                        value={it.quantity}
                        onChange={(e) => updateItem(idx, 'quantity', e.target.value)}
                        required
                      />
                    </div>
                    <span className="text-[10px] font-mono text-[#657369] dark:text-[#9AA99E]">
                      {selectedProd?.baseUom || 'UNIT'}
                    </span>
                    <div className="w-28">
                      <Input
                        aria-label={`Unit price line ${idx + 1}`}
                        type="text"
                        inputMode="decimal"
                        placeholder="0.00"
                        value={String(it.unitPrice)}
                        onChange={(e) => updateItem(idx, 'unitPrice', e.target.value)}
                        required
                      />
                    </div>
                    <span className="text-xs font-mono text-[#18231D] dark:text-[#EEF3EA] whitespace-nowrap min-w-[78px] text-right">
                      {lineSubtotal !== null ? formatCurrency(lineSubtotal, currency || currentOrg?.defaultCurrency || 'USD') : '—'}
                    </span>
                    {items.length > 1 && (
                      <button
                        type="button"
                        onClick={() => removeItemRow(idx)}
                        aria-label={`Remove order line ${idx + 1}`}
                        className="p-2 text-[#8A988E] hover:text-rose-500 transition-colors cursor-pointer"
                      >
                        <Trash2 className="w-4 h-4" />
                      </button>
                    )}
                  </div>
                );
              })}
            </div>
            <div className="flex items-center justify-end gap-2 pt-2 text-xs font-mono text-[#18231D] dark:text-[#EEF3EA]">
              <span className="text-[#657369] dark:text-[#9AA99E]">Estimated Total:</span>
              <span className="font-bold text-sm">
                {(() => {
                  const total = computeOrderTotal();
                  return total !== null ? formatCurrency(total, currency || currentOrg?.defaultCurrency || 'USD') : '—';
                })()}
              </span>
            </div>
          </div>

          <div className="flex justify-end gap-2 pt-3 border-t border-[#D9E1D7] dark:border-[#26362E]">
            <Button type="button" variant="ghost" onClick={() => setIsCreateOpen(false)}>
              Cancel
            </Button>
            <Button type="submit" isLoading={isSubmitting}>
              Submit Order
            </Button>
          </div>
        </form>
      </Modal>

      {/* Inspect Order Details Modal */}
      <Modal
        isOpen={!!inspectOrder}
        onClose={() => {
          setInspectOrder(null);
          setInspectReservation(null);
        }}
        title={`Order Details · ${inspectOrder?.orderNumber}`}
        description={`Customer Ref: ${inspectOrder?.customerReference || 'N/A'}`}
        maxWidth="lg"
      >
        {inspectOrder && (
          <div className="space-y-4">
            <div className="grid grid-cols-2 sm:grid-cols-3 gap-3 p-3 rounded-xl bg-[#E9EEE6]/50 dark:bg-[#1B2922]/50 border border-[#D9E1D7] dark:border-[#26362E] text-xs font-mono">
              <div>
                <span className="text-[#657369] dark:text-[#9AA99E] block">Status:</span>
                <span className="font-bold text-[#18231D] dark:text-[#EEF3EA]">{inspectOrder.status}</span>
              </div>
              <div>
                <span className="text-[#657369] dark:text-[#9AA99E] block">Total Amount:</span>
                <span className="font-bold text-[#456B1F] dark:text-[#C6F36B]">
                  {formatCurrency(inspectOrder.totalAmount, inspectOrder.currency)}
                </span>
              </div>
              <div>
                <span className="text-[#657369] dark:text-[#9AA99E] block">Reservation Lock:</span>
                <span className="font-bold text-[#147C68] dark:text-[#6CD8C0]">
                  {inspectReservation ? inspectReservation.status : 'NONE'}
                </span>
              </div>
            </div>

            <div className="space-y-2">
              <span className="text-xs font-semibold text-[#18231D] dark:text-[#EEF3EA]">Order Items</span>
              <div className="rounded-xl border border-[#D9E1D7] dark:border-[#26362E] overflow-hidden">
                <Table>
                  <TableHead>
                    <tr>
                      <TableHeader>SKU</TableHeader>
                      <TableHeader>Product Name</TableHeader>
                      <TableHeader>Qty (UOM)</TableHeader>
                      <TableHeader>Unit Price</TableHeader>
                    </tr>
                  </TableHead>
                  <TableBody>
                    {inspectOrder.items.map((it) => (
                      <TableRow key={it.id}>
                        <TableCell className="font-mono text-[#147C68] dark:text-[#6CD8C0] font-semibold">{it.skuSnapshot}</TableCell>
                        <TableCell className="text-[#18231D] dark:text-[#EEF3EA]">{it.nameSnapshot}</TableCell>
                        <TableCell className="font-mono font-bold text-[#18231D] dark:text-[#EEF3EA]">
                          {formatQuantity(it.quantity, it.uomSnapshot)}
                        </TableCell>
                        <TableCell className="font-mono text-[#657369] dark:text-[#9AA99E]">
                          {formatCurrency(it.unitPrice, inspectOrder.currency)}
                        </TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              </div>
            </div>

            <div className="flex flex-wrap items-center justify-between gap-2 pt-2">
              <div className="flex items-center gap-2">
                {inspectReservation?.status === 'ACTIVE' && canRelease && (
                  <Button
                    variant="outline"
                    size="sm"
                    onClick={() => void handleReleaseReservation(inspectOrder.id)}
                  >
                    Release Reservation
                  </Button>
                )}
                {inspectOrder.status === 'PENDING' && inspectReservation?.status === 'RELEASED' && canReserve && (
                  <Button
                    variant="primary"
                    size="sm"
                    onClick={() => void handleReserve(inspectOrder.id)}
                  >
                    Re-Reserve Stock
                  </Button>
                )}
              </div>
              <Button
                variant="secondary"
                onClick={() => {
                  setInspectOrder(null);
                  setInspectReservation(null);
                }}
              >
                Close
              </Button>
            </div>
          </div>
        )}
      </Modal>

      {/* Cancel Order Confirm Dialog */}
      <ConfirmDialog
        isOpen={!!orderToCancel}
        onClose={() => setOrderToCancel(null)}
        onConfirm={confirmCancelOrder}
        title="Cancel Customer Order"
        message="Are you sure you want to cancel this order? Any active warehouse inventory reservations held for this order will be released back into available stock."
        confirmText="Cancel Order"
        variant="danger"
        isLoading={isCancelling}
      />
    </div>
  );
};
