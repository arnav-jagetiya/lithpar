import React, { useState, useEffect, useRef } from 'react';
import {
  getReservationApi,
  getReservationByOrderIdApi,
  releaseReservationApi,
  reserveOrderApi,
} from '../../api/reservations';
import { listOrdersApi } from '../../api/orders';
import { listProductsApi } from '../../api/products';
import { listWarehousesApi } from '../../api/warehouses';
import { useAuth } from '../../context/AuthContext';
import { useToast } from '../../context/ToastContext';
import type { Reservation } from '../../types/reservation';
import type { Order } from '../../types/order';
import type { Product } from '../../types/product';
import type { Warehouse as WarehouseType } from '../../types/warehouse';
import { Button } from '../../components/common/Button';
import { Input } from '../../components/common/Input';
import { Select } from '../../components/common/Select';
import { Card } from '../../components/common/Card';
import { Badge } from '../../components/common/Badge';
import { ConfirmDialog } from '../../components/common/ConfirmDialog';
import { IdempotencyExpiredBanner } from '../../components/common/IdempotencyExpiredBanner';
import { Table, TableHead, TableHeader, TableBody, TableRow, TableCell } from '../../components/common/Table';
import { TableSkeleton } from '../../components/common/Skeleton';
import { BookmarkCheck, Search } from 'lucide-react';
import { formatOrgTimestamp, formatQuantity } from '../../utils/formatters';
import {
  resetPayloadBoundKey,
  resolveMutationError,
  resolvePayloadBoundKey,
  type ExpiredIdempotencyResource,
  type PayloadBoundKeyEntry,
} from '../../utils/idempotency';

const UUID_REGEX = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export const ReservationsPage: React.FC = () => {
  const { hasPermission, currentOrg } = useAuth();
  const toast = useToast();
  const canRelease = hasPermission('reservation:release');
  const canReserve = hasPermission('reservation:create');

  const [searchId, setSearchId] = useState('');
  const [searchType, setSearchType] = useState<'order' | 'reservation'>('order');
  const [reservation, setReservation] = useState<Reservation | null>(null);
  const [isLoading, setIsLoading] = useState(false);
  const [isMutating, setIsMutating] = useState(false);
  const [isReleaseConfirmOpen, setIsReleaseConfirmOpen] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [expiredResource, setExpiredResource] = useState<ExpiredIdempotencyResource | null>(null);
  const [expiredMessage, setExpiredMessage] = useState<string | null>(null);
  const mutationKeyRef = useRef<PayloadBoundKeyEntry | null>(null);

  // Lookup catalogs + recent orders helper
  const [recentOrders, setRecentOrders] = useState<Order[]>([]);
  const [products, setProducts] = useState<Product[]>([]);
  const [warehouses, setWarehouses] = useState<WarehouseType[]>([]);
  const [selectedOrderPicker, setSelectedOrderPicker] = useState<string>('');

  useEffect(() => {
    let isMounted = true;
    const fetchHelperCatalogs = async () => {
      const [ordersResult, productsResult, warehousesResult] = await Promise.allSettled([
        listOrdersApi(undefined, 30),
        listProductsApi(undefined, false),
        listWarehousesApi(undefined, false),
      ]);
      if (!isMounted) return;
      if (ordersResult.status === 'fulfilled') setRecentOrders(ordersResult.value);
      if (productsResult.status === 'fulfilled') setProducts(productsResult.value);
      if (warehousesResult.status === 'fulfilled') setWarehouses(warehousesResult.value);
    };
    void fetchHelperCatalogs();
    return () => { isMounted = false; };
  }, []);

  const executeLookup = async (id: string, type: 'order' | 'reservation') => {
    const trimmed = id.trim();
    if (!trimmed) return;

    if (!UUID_REGEX.test(trimmed)) {
      setError(`Invalid UUID format. Expected a 36-character hexadecimal UUID, but received: "${trimmed}". Select an order from the list or verify the identifier.`);
      setReservation(null);
      return;
    }

    setIsLoading(true);
    setError(null);
    setReservation(null);
    try {
      let res: Reservation;
      if (type === 'order') {
        res = await getReservationByOrderIdApi(trimmed);
      } else {
        res = await getReservationApi(trimmed);
      }
      setReservation(res);
    } catch (err: unknown) {
      if (err instanceof Error) {
        setError(err.message);
      } else {
        setError('No active reservation record found for this identifier.');
      }
    } finally {
      setIsLoading(false);
    }
  };

  const handleSearch = async (e: React.FormEvent) => {
    e.preventDefault();
    executeLookup(searchId, searchType);
  };

  const handleOrderPickerChange = (orderId: string) => {
    setSelectedOrderPicker(orderId);
    if (orderId) {
      setSearchType('order');
      setSearchId(orderId);
      executeLookup(orderId, 'order');
    }
  };

  const handleReleaseReservation = async () => {
    if (!reservation) return;
    setExpiredResource(null);
    setExpiredMessage(null);
    setIsMutating(true);
    try {
      const updated = await releaseReservationApi(
        reservation.id,
        resolvePayloadBoundKey(mutationKeyRef, 'reservation:release', { reservationId: reservation.id })
      );
      resetPayloadBoundKey(mutationKeyRef);
      setReservation(updated);
      setIsReleaseConfirmOpen(false);
      toast.success('Reservation released', 'Allocated units have been returned to available inventory.');
    } catch (err: unknown) {
      setIsReleaseConfirmOpen(false);
      const resolved = resolveMutationError(err, mutationKeyRef, 'Failed to release reservation.');
      if (resolved.expiredResource) {
        setExpiredResource(resolved.expiredResource);
        setExpiredMessage(resolved.message);
      }
      toast.error('Release failed', resolved.message);
    } finally {
      setIsMutating(false);
    }
  };

  const handleReReserveOrder = async () => {
    if (!reservation) return;
    setExpiredResource(null);
    setExpiredMessage(null);
    setIsMutating(true);
    try {
      const updated = await reserveOrderApi(
        reservation.orderId,
        resolvePayloadBoundKey(mutationKeyRef, 'reservation:reserve', { orderId: reservation.orderId })
      );
      resetPayloadBoundKey(mutationKeyRef);
      setReservation(updated);
      toast.success('Reservation re-allocated', 'Priority warehouse stock locked for this pending order.');
    } catch (err: unknown) {
      const resolved = resolveMutationError(err, mutationKeyRef, 'Failed to re-reserve stock for order.');
      if (resolved.expiredResource) {
        setExpiredResource(resolved.expiredResource);
        setExpiredMessage(resolved.message);
      }
      toast.error('Re-reservation failed', resolved.message);
    } finally {
      setIsMutating(false);
    }
  };

  const resolveProductDisplay = (productId: string) => {
    const product = products.find((p) => p.id === productId);
    return product ? `${product.sku} — ${product.name}` : productId;
  };

  const resolveProductUom = (productId: string) => {
    return products.find((p) => p.id === productId)?.baseUom;
  };

  const resolveWarehouseDisplay = (warehouseId: string) => {
    const warehouse = warehouses.find((w) => w.id === warehouseId);
    return warehouse ? `${warehouse.code} (${warehouse.name})` : warehouseId;
  };

  const getStatusBadge = (st: string) => {
    switch (st) {
      case 'ACTIVE':
        return <Badge variant="success" dot>ACTIVE</Badge>;
      case 'EXPIRED':
        return <Badge variant="warning">EXPIRED</Badge>;
      case 'CONSUMED':
      case 'FULFILLED':
        return <Badge variant="info">CONSUMED</Badge>;
      case 'RELEASED':
        return <Badge variant="neutral">RELEASED</Badge>;
      default:
        return <Badge>{st}</Badge>;
    }
  };

  return (
    <div className="space-y-6">
      {/* Header */}
      <div>
        <h1 className="text-xl sm:text-2xl font-bold text-[#18231D] dark:text-[#EEF3EA] tracking-tight">Active Stock Reservations</h1>
        <p className="text-xs text-[#657369] dark:text-[#9AA99E] mt-1">
          Inspect distributed two-phase reservation allocations, expiration deadlines, and multi-warehouse locks.
        </p>
      </div>

      <IdempotencyExpiredBanner
        expired={expiredResource}
        message={expiredMessage}
        onDismiss={() => {
          setExpiredResource(null);
          setExpiredMessage(null);
        }}
      />

      {/* Lookup Controls */}
      <Card className="space-y-4">
        {recentOrders.length > 0 && (
          <div className="pb-3 border-b border-[#D9E1D7] dark:border-[#26362E]">
            <Select
              label="Quick Picker — Select From Active / Recent Orders"
              value={selectedOrderPicker}
              onChange={(e) => handleOrderPickerChange(e.target.value)}
              options={[
                { value: '', label: 'Select an order to inspect its stock allocations...' },
                ...recentOrders.map((o) => ({
                  value: o.id,
                  label: `${o.orderNumber} (${o.status}) — ${o.customerReference || 'No customer ref'}`,
                })),
              ]}
            />
          </div>
        )}

        <form onSubmit={handleSearch} className="flex flex-col sm:flex-row items-end gap-3">
          <div className="w-full sm:w-48">
            <Select
              label="Lookup By"
              value={searchType}
              onChange={(e) => setSearchType(e.target.value as 'order' | 'reservation')}
              options={[
                { value: 'order', label: 'Order UUID' },
                { value: 'reservation', label: 'Reservation UUID' },
              ]}
            />
          </div>

          <div className="flex-1 w-full">
            <Input
              label={searchType === 'order' ? 'Enter Order ID (UUID)' : 'Enter Reservation ID (UUID)'}
              placeholder="e.g. 550e8400-e29b-41d4-a716-446655440000"
              value={searchId}
              onChange={(e) => setSearchId(e.target.value)}
              required
            />
          </div>

          <Button type="submit" isLoading={isLoading} icon={<Search className="w-4 h-4" />}>
            Lookup Allocation
          </Button>
        </form>
      </Card>

      {/* Results */}
      {isLoading ? (
        <TableSkeleton rows={4} cols={5} />
      ) : error ? (
        <div className="p-4 rounded-xl bg-amber-500/10 border border-amber-500/30 text-amber-700 dark:text-amber-300 text-xs">
          {error}
        </div>
      ) : reservation ? (
        <div className="space-y-6 animate-in fade-in duration-150">
          {/* Reservation Summary */}
          <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3">
            <span className="text-xs font-mono text-[#657369] dark:text-[#9AA99E]">
              Reservation ID: {reservation.id} · Order ID: {reservation.orderId}
            </span>
            <div className="flex items-center gap-2">
              {reservation.status === 'ACTIVE' && canRelease && (
                <Button
                  size="sm"
                  variant="outline"
                  isLoading={isMutating}
                  onClick={() => {
                    resetPayloadBoundKey(mutationKeyRef);
                    setExpiredResource(null);
                    setExpiredMessage(null);
                    setIsReleaseConfirmOpen(true);
                  }}
                >
                  Release Reservation
                </Button>
              )}
              {reservation.status === 'RELEASED' && canReserve && (
                <Button
                  size="sm"
                  variant="primary"
                  isLoading={isMutating}
                  onClick={() => {
                    resetPayloadBoundKey(mutationKeyRef);
                    void handleReReserveOrder();
                  }}
                >
                  Re-Reserve Stock
                </Button>
              )}
            </div>
          </div>

          <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
            <Card className="space-y-1">
              <span className="text-xs text-[#657369] dark:text-[#9AA99E] uppercase font-mono">Status</span>
              <div className="pt-1">{getStatusBadge(reservation.status)}</div>
            </Card>

            <Card className="space-y-1">
              <span className="text-xs text-[#657369] dark:text-[#9AA99E] uppercase font-mono">Expires At</span>
              <p className="text-sm font-bold text-[#18231D] dark:text-[#EEF3EA] font-mono pt-1">
                {reservation.expiresAt
                  ? formatOrgTimestamp(reservation.expiresAt, currentOrg?.timezone)
                  : reservation.status === 'CONSUMED'
                    ? 'Cleared (Confirmed)'
                    : 'Not Scheduled'}
              </p>
            </Card>

            <Card className="space-y-1">
              <span className="text-xs text-[#657369] dark:text-[#9AA99E] uppercase font-mono">Total Allocation Lines</span>
              <p className="text-sm font-bold text-[#147C68] dark:text-[#6CD8C0] font-mono pt-1">
                {reservation.allocations.length} line allocations
              </p>
            </Card>
          </div>

          {/* Allocation Table */}
          <div className="space-y-2">
            <h3 className="text-sm font-semibold text-[#18231D] dark:text-[#EEF3EA]">Facility Allocation Breakdown</h3>
            <Table>
              <TableHead>
                <tr>
                  <TableHeader>Order Item</TableHeader>
                  <TableHeader>Product (SKU)</TableHeader>
                  <TableHeader>Facility</TableHeader>
                  <TableHeader>Allocated Quantity</TableHeader>
                  <TableHeader>Allocated At</TableHeader>
                </tr>
              </TableHead>
              <TableBody>
                {reservation.allocations.map((a) => (
                  <TableRow key={a.id}>
                    <TableCell className="font-mono text-xs text-[#657369] dark:text-[#9AA99E]">{a.orderItemId}</TableCell>
                    <TableCell className="text-xs text-[#147C68] dark:text-[#6CD8C0] font-semibold">
                      {resolveProductDisplay(a.productId)}
                    </TableCell>
                    <TableCell className="font-mono text-xs text-[#18231D] dark:text-[#EEF3EA]">
                      {resolveWarehouseDisplay(a.warehouseId)}
                    </TableCell>
                    <TableCell className="font-mono font-bold text-[#456B1F] dark:text-[#C6F36B]">
                      {formatQuantity(a.quantity, resolveProductUom(a.productId))}
                    </TableCell>
                    <TableCell className="font-mono text-xs text-[#8A988E] dark:text-[#6C7D71]">
                      {formatOrgTimestamp(a.createdAt, currentOrg?.timezone)}
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </div>
        </div>
      ) : (
        <Card className="p-8 text-center text-[#657369] dark:text-[#9AA99E] space-y-2">
          <BookmarkCheck className="w-8 h-8 text-[#456B1F] dark:text-[#C6F36B] mx-auto" />
          <h3 className="text-sm font-semibold text-[#18231D] dark:text-[#EEF3EA]">No Reservation Selected</h3>
          <p className="text-xs text-[#657369] dark:text-[#9AA99E] max-w-sm mx-auto">
            Search by Order UUID to inspect the locked allocations and scheduled expiration deadline.
          </p>
        </Card>
      )}

      <ConfirmDialog
        isOpen={isReleaseConfirmOpen}
        onClose={() => setIsReleaseConfirmOpen(false)}
        onConfirm={() => void handleReleaseReservation()}
        title="Release Active Stock Reservation"
        message="Releasing this reservation immediately unlocks the allocated units back to Available to Promise (ATP) inventory while keeping the order PENDING so it can be re-reserved later."
        confirmLabel="Release Reservation"
        variant="danger"
        isLoading={isMutating}
      />
    </div>
  );
};
