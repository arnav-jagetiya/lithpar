import React, { useEffect, useState, useCallback, useRef } from 'react';
import { useAuth } from '../../context/AuthContext';
import { useToast } from '../../context/ToastContext';
import { isAbortError } from '../../api/client';
import {
  compareDecimals,
  formatOrgTimestamp,
  formatQuantity,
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
import {
  getBalancesApi,
  listTransactionsApi,
  receiveStockApi,
  adjustStockApi,
  recordOpeningBalanceApi,
} from '../../api/inventory';
import { listProductsApi } from '../../api/products';
import { listWarehousesApi } from '../../api/warehouses';
import type { InventoryBalance, InventoryTransaction } from '../../types/inventory';
import type { Product } from '../../types/product';
import type { Warehouse as WarehouseType } from '../../types/warehouse';
import { Button } from '../../components/common/Button';
import { Input } from '../../components/common/Input';
import { Select } from '../../components/common/Select';
import { Modal } from '../../components/common/Modal';
import { Badge } from '../../components/common/Badge';
import { IdempotencyExpiredBanner } from '../../components/common/IdempotencyExpiredBanner';
import { Table, TableHead, TableHeader, TableBody, TableRow, TableCell } from '../../components/common/Table';
import { TableSkeleton } from '../../components/common/Skeleton';
import { EmptyState } from '../../components/common/EmptyState';
import {
  Boxes,
  ArrowDownLeft,
  SlidersHorizontal,
  BookmarkPlus,
  History,
  Search,
  X,
  RotateCcw,
} from 'lucide-react';

export const InventoryPage: React.FC = () => {
  const { hasPermission, currentOrg } = useAuth();
  const toast = useToast();
  const canReceive = hasPermission('inventory:receive');
  const canAdjust = hasPermission('inventory:adjust');

  const receiveKeyRef = useRef<PayloadBoundKeyEntry | null>(null);
  const adjustKeyRef = useRef<PayloadBoundKeyEntry | null>(null);
  const openingKeyRef = useRef<PayloadBoundKeyEntry | null>(null);

  const [activeTab, setActiveTab] = useState<'balances' | 'transactions'>('balances');
  const [balances, setBalances] = useState<InventoryBalance[]>([]);
  const [transactions, setTransactions] = useState<InventoryTransaction[]>([]);
  const [products, setProducts] = useState<Product[]>([]);
  const [warehouses, setWarehouses] = useState<WarehouseType[]>([]);

  // Filter states
  const [selectedProduct, setSelectedProduct] = useState('');
  const [selectedWarehouse, setSelectedWarehouse] = useState('');
  const [searchQuery, setSearchQuery] = useState('');
  const [txTypeFilter, setTxTypeFilter] = useState('');
  const [txSearch, setTxSearch] = useState('');
  const [isLoading, setIsLoading] = useState(true);

  // Modals
  const [isReceiveOpen, setIsReceiveOpen] = useState(false);
  const [isAdjustOpen, setIsAdjustOpen] = useState(false);
  const [isOpeningOpen, setIsOpeningOpen] = useState(false);
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);
  const [expiredResource, setExpiredResource] = useState<ExpiredIdempotencyResource | null>(null);

  // Modal form states
  const [modalProduct, setModalProduct] = useState('');
  const [modalWarehouse, setModalWarehouse] = useState('');
  const [modalQuantity, setModalQuantity] = useState('1');
  const [modalDelta, setModalDelta] = useState('1');
  const [modalReason, setModalReason] = useState('');
  const [modalNotes, setModalNotes] = useState('');

  // 1. Fetch catalogs (products & warehouses) once on component mount
  useEffect(() => {
    const controller = new AbortController();
    const loadCatalogs = async () => {
      try {
        const [prods, whs] = await Promise.all([
          listProductsApi(undefined, false, controller.signal),
          listWarehousesApi(undefined, false, controller.signal),
        ]);
        if (!controller.signal.aborted) {
          setProducts(prods);
          setWarehouses(whs);
        }
      } catch (err: unknown) {
        if (isAbortError(err)) return;
        if (!controller.signal.aborted && err instanceof Error) {
          toast.error('Failed to load catalogs', err.message);
        }
      }
    };
    void loadCatalogs();
    return () => {
      controller.abort();
    };
  }, [toast]);

  // 2. Load tab-specific inventory data when activeTab or server filters change
  const loadData = useCallback(async (signal?: AbortSignal) => {
    try {
      if (activeTab === 'balances') {
        const balData = await getBalancesApi(selectedProduct || undefined, selectedWarehouse || undefined, signal);
        if (!signal?.aborted) {
          setBalances(balData);
        }
      } else {
        const txData = await listTransactionsApi(100, signal);
        if (!signal?.aborted) {
          setTransactions(txData);
        }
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
  }, [activeTab, selectedProduct, selectedWarehouse, toast]);

  useEffect(() => {
    const controller = new AbortController();
    const run = async () => {
      try {
        await loadData(controller.signal);
      } catch (err: unknown) {
        if (isAbortError(err)) return;
      }
    };
    void run();
    return () => {
      controller.abort();
    };
  }, [loadData]);

  const activeProducts = products.filter((p) => p.active !== false);
  const activeWarehouses = warehouses.filter((w) => w.active !== false);
  const selectedModalProduct = products.find((p) => p.id === modalProduct);

  const handleReceiveStock = async (e: React.FormEvent) => {
    e.preventDefault();
    setFormError(null);
    setExpiredResource(null);
    const errMsg = validateDecimalInput(modalQuantity, {
      allowFractional: selectedModalProduct?.allowFractional ?? true,
      allowNegative: false,
      allowZero: false,
      fieldName: 'Quantity to receive',
    });
    if (errMsg) {
      setFormError(errMsg);
      return;
    }

    const requestPayload = {
      productId: modalProduct,
      warehouseId: modalWarehouse,
      quantity: normalizeDecimalString(modalQuantity),
      notes: modalNotes.trim() || undefined,
    };

    setIsSubmitting(true);
    try {
      await receiveStockApi(
        requestPayload,
        resolvePayloadBoundKey(receiveKeyRef, 'inventory:receive', requestPayload)
      );
      resetPayloadBoundKey(receiveKeyRef);
      setIsReceiveOpen(false);
      toast.success('Stock received and ledger entry recorded successfully.');
      setIsLoading(true);
      await loadData();
    } catch (err: unknown) {
      const resolved = resolveMutationError(err, receiveKeyRef, 'Failed to receive stock.');
      setFormError(resolved.message);
      setExpiredResource(resolved.expiredResource);
    } finally {
      setIsSubmitting(false);
    }
  };

  const handleAdjustStock = async (e: React.FormEvent) => {
    e.preventDefault();
    setFormError(null);
    setExpiredResource(null);
    const errMsg = validateDecimalInput(modalDelta, {
      allowFractional: selectedModalProduct?.allowFractional ?? true,
      allowNegative: true,
      allowZero: false,
      fieldName: 'Adjustment delta',
    });
    if (errMsg) {
      setFormError(errMsg);
      return;
    }

    const requestPayload = {
      productId: modalProduct,
      warehouseId: modalWarehouse,
      delta: normalizeDecimalString(modalDelta),
      reason: modalReason.trim(),
    };

    setIsSubmitting(true);
    try {
      await adjustStockApi(
        requestPayload,
        resolvePayloadBoundKey(adjustKeyRef, 'inventory:adjust', requestPayload)
      );
      resetPayloadBoundKey(adjustKeyRef);
      setIsAdjustOpen(false);
      toast.success('Stock adjusted with mandatory audit reason recorded.');
      setIsLoading(true);
      await loadData();
    } catch (err: unknown) {
      const resolved = resolveMutationError(err, adjustKeyRef, 'Failed to adjust stock.');
      setFormError(resolved.message);
      setExpiredResource(resolved.expiredResource);
    } finally {
      setIsSubmitting(false);
    }
  };

  const handleOpeningBalance = async (e: React.FormEvent) => {
    e.preventDefault();
    setFormError(null);
    setExpiredResource(null);
    const errMsg = validateDecimalInput(modalQuantity, {
      allowFractional: selectedModalProduct?.allowFractional ?? true,
      allowNegative: false,
      allowZero: false,
      fieldName: 'Initial quantity',
    });
    if (errMsg) {
      setFormError(errMsg);
      return;
    }

    const requestPayload = {
      productId: modalProduct,
      warehouseId: modalWarehouse,
      quantity: normalizeDecimalString(modalQuantity),
      notes: modalNotes.trim() || undefined,
    };

    setIsSubmitting(true);
    try {
      await recordOpeningBalanceApi(
        requestPayload,
        resolvePayloadBoundKey(openingKeyRef, 'inventory:opening-balance', requestPayload)
      );
      resetPayloadBoundKey(openingKeyRef);
      setIsOpeningOpen(false);
      toast.success('Opening balance established successfully.');
      setIsLoading(true);
      await loadData();
    } catch (err: unknown) {
      const resolved = resolveMutationError(err, openingKeyRef, 'Failed to establish opening balance.');
      setFormError(resolved.message);
      setExpiredResource(resolved.expiredResource);
    } finally {
      setIsSubmitting(false);
    }
  };

  const getProductName = (id: string) => {
    const p = products.find((x) => x.id === id);
    return p ? `${p.sku} — ${p.name}` : id;
  };

  const getWarehouseName = (id: string) => {
    const w = warehouses.find((x) => x.id === id);
    return w ? `${w.code} (${w.name})` : id;
  };

  const filteredBalances = balances.filter((b) => {
    if (!searchQuery.trim()) return true;
    const q = searchQuery.toLowerCase().trim();
    const prod = products.find((p) => p.id === b.productId);
    const wh = warehouses.find((w) => w.id === b.warehouseId);
    return Boolean(
      (prod?.name.toLowerCase().includes(q)) ||
      (prod?.sku.toLowerCase().includes(q)) ||
      (wh?.name.toLowerCase().includes(q)) ||
      (wh?.code.toLowerCase().includes(q))
    );
  });

  const filteredTransactions = transactions.filter((tx) => {
    if (txTypeFilter && tx.transactionType !== txTypeFilter) return false;
    if (txSearch.trim()) {
      const q = txSearch.toLowerCase().trim();
      const matchesId = tx.id.toLowerCase().includes(q);
      const matchesRef = Boolean(
        (tx.referenceId && tx.referenceId.toLowerCase().includes(q)) ||
        (tx.referenceType && tx.referenceType.toLowerCase().includes(q))
      );
      const matchesNotes = Boolean(tx.notes && tx.notes.toLowerCase().includes(q));
      return matchesId || matchesRef || matchesNotes;
    }
    return true;
  });

  return (
    <div className="space-y-6">
      {/* Header */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4">
        <div>
          <h1 className="text-xl sm:text-2xl font-bold text-slate-900 dark:text-white tracking-tight">Inventory Balances & Ledger</h1>
          <p className="text-xs text-slate-500 dark:text-slate-400 mt-1">
            Real-time physical on-hand, locked reservations, and double-entry transaction ledgers.
          </p>
        </div>

        <div className="flex items-center gap-2">
          {canReceive && (
            <>
              <Button
                variant="outline"
                size="sm"
                onClick={() => {
                  setFormError(null);
                  setExpiredResource(null);
                  resetPayloadBoundKey(openingKeyRef);
                  if (activeProducts[0]) setModalProduct(activeProducts[0].id);
                  if (activeWarehouses[0]) setModalWarehouse(activeWarehouses[0].id);
                  setIsOpeningOpen(true);
                }}
                icon={<BookmarkPlus className="w-3.5 h-3.5" />}
              >
                Opening Balance
              </Button>
              <Button
                size="sm"
                onClick={() => {
                  setFormError(null);
                  setExpiredResource(null);
                  resetPayloadBoundKey(receiveKeyRef);
                  if (activeProducts[0]) setModalProduct(activeProducts[0].id);
                  if (activeWarehouses[0]) setModalWarehouse(activeWarehouses[0].id);
                  setIsReceiveOpen(true);
                }}
                icon={<ArrowDownLeft className="w-3.5 h-3.5" />}
              >
                Receive Stock
              </Button>
            </>
          )}

          {canAdjust && (
            <Button
              variant="secondary"
              size="sm"
              onClick={() => {
                setFormError(null);
                setExpiredResource(null);
                resetPayloadBoundKey(adjustKeyRef);
                if (activeProducts[0]) setModalProduct(activeProducts[0].id);
                if (activeWarehouses[0]) setModalWarehouse(activeWarehouses[0].id);
                setIsAdjustOpen(true);
              }}
              icon={<SlidersHorizontal className="w-3.5 h-3.5" />}
            >
              Adjust Stock
            </Button>
          )}
        </div>
      </div>

      {/* Tabs */}
      <div className="flex items-center gap-2 border-b border-[#D9E1D7] dark:border-[#26362E]">
        <button
          onClick={() => {
            setIsLoading(true);
            setActiveTab('balances');
          }}
          className={`px-4 py-2.5 text-xs font-semibold border-b-2 transition-colors cursor-pointer ${
            activeTab === 'balances'
              ? 'border-[#456B1F] dark:border-[#C6F36B] text-[#456B1F] dark:text-[#C6F36B]'
              : 'border-transparent text-[#657369] dark:text-[#9AA99E] hover:text-[#18231D] dark:hover:text-[#EEF3EA]'
          }`}
        >
          Facility Balances
        </button>
        <button
          onClick={() => {
            setIsLoading(true);
            setActiveTab('transactions');
          }}
          className={`px-4 py-2.5 text-xs font-semibold border-b-2 transition-colors cursor-pointer ${
            activeTab === 'transactions'
              ? 'border-[#456B1F] dark:border-[#C6F36B] text-[#456B1F] dark:text-[#C6F36B]'
              : 'border-transparent text-[#657369] dark:text-[#9AA99E] hover:text-[#18231D] dark:hover:text-[#EEF3EA]'
          }`}
        >
          Transaction Ledger History
        </button>
      </div>

      {/* Filters (for balances) */}
      {activeTab === 'balances' && (
        <div className="space-y-3 bg-white dark:bg-[#111A17] p-3.5 rounded-xl border border-[#D9E1D7] dark:border-[#26362E] shadow-sm">
          <div className="grid grid-cols-1 md:grid-cols-3 gap-3">
            <div className="relative">
              <label htmlFor="inventory-search" className="block text-xs font-semibold text-[#18231D] dark:text-[#EEF3EA] mb-1.5">
                Quick Search
              </label>
              <div className="relative">
                <Search className="w-4 h-4 text-[#8A988E] dark:text-[#6C7D71] absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none" />
                <input
                  id="inventory-search"
                  type="text"
                  placeholder="Filter by SKU or name..."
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
              label="Filter by Product"
              value={selectedProduct}
              onChange={(e) => {
                setIsLoading(true);
                setSelectedProduct(e.target.value);
              }}
              options={[
                { value: '', label: 'All Products' },
                ...products.map((p) => ({ value: p.id, label: `${p.sku} — ${p.name}` })),
              ]}
            />

            <Select
              label="Filter by Warehouse"
              value={selectedWarehouse}
              onChange={(e) => {
                setIsLoading(true);
                setSelectedWarehouse(e.target.value);
              }}
              options={[
                { value: '', label: 'All Facilities' },
                ...warehouses.map((w) => ({ value: w.id, label: `${w.code} — ${w.name}` })),
              ]}
            />
          </div>

          <div className="flex items-center justify-between pt-2 border-t border-[#D9E1D7] dark:border-[#26362E] text-xs">
            <span className="text-[#657369] dark:text-[#9AA99E] font-mono">
              Showing {filteredBalances.length} of {balances.length} balance record(s)
            </span>
            {(selectedProduct || selectedWarehouse || searchQuery) && (
              <button
                type="button"
                onClick={() => {
                  setIsLoading(true);
                  setSelectedProduct('');
                  setSelectedWarehouse('');
                  setSearchQuery('');
                }}
                className="inline-flex items-center gap-1 text-[#456B1F] dark:text-[#C6F36B] hover:underline font-medium cursor-pointer"
              >
                <RotateCcw className="w-3 h-3" />
                Reset Balances Filters
              </button>
            )}
          </div>
        </div>
      )}

      {/* Filters (for ledger transactions) */}
      {activeTab === 'transactions' && (
        <div className="space-y-3 bg-white dark:bg-[#111A17] p-3.5 rounded-xl border border-[#D9E1D7] dark:border-[#26362E] shadow-sm">
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
            <div className="relative">
              <label htmlFor="tx-search" className="block text-xs font-semibold text-[#18231D] dark:text-[#EEF3EA] mb-1.5">
                Reference / Notes Search
              </label>
              <div className="relative">
                <Search className="w-4 h-4 text-[#8A988E] dark:text-[#6C7D71] absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none" />
                <input
                  id="tx-search"
                  type="text"
                  placeholder="Search reference, transaction ID, or notes..."
                  value={txSearch}
                  onChange={(e) => setTxSearch(e.target.value)}
                  className="w-full bg-[#F9FAF7] dark:bg-[#16221E] text-xs text-[#18231D] dark:text-[#EEF3EA] caret-[#18231D] dark:caret-[#EEF3EA] rounded-lg pl-9 pr-8 py-2 border border-[#D9E1D7] dark:border-[#26362E] outline-none focus:border-[#456B1F] dark:focus:border-[#C6F36B] focus:ring-2 focus:ring-[#456B1F]/20 dark:focus:ring-[#C6F36B]/20 transition-colors"
                />
                {txSearch && (
                  <button
                    type="button"
                    onClick={() => setTxSearch('')}
                    className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[#8A988E] hover:text-[#18231D] dark:hover:text-[#EEF3EA] p-0.5 rounded cursor-pointer"
                  >
                    <X className="w-3.5 h-3.5" />
                  </button>
                )}
              </div>
            </div>

            <Select
              label="Transaction Type"
              value={txTypeFilter}
              onChange={(e) => setTxTypeFilter(e.target.value)}
              options={[
                { value: '', label: 'All Transaction Types' },
                { value: 'RECEIPT', label: 'RECEIPT — Supplier Stock Receipt' },
                { value: 'ADJUSTMENT', label: 'ADJUSTMENT — Cycle Count / Discrepancy Correction' },
                { value: 'TRANSFER', label: 'TRANSFER — Inter-Warehouse Stock Relocation' },
                { value: 'RESERVATION_ALLOCATION', label: 'RESERVATION_ALLOCATION — Two-Phase Lock' },
                { value: 'RESERVATION_RELEASE', label: 'RESERVATION_RELEASE — Expiry / Cancellation' },
                { value: 'ORDER_FULFILLMENT', label: 'ORDER_FULFILLMENT — Shipment Depletion' },
                { value: 'OPENING_BALANCE', label: 'OPENING_BALANCE — Initial Facility Stock' },
              ]}
            />
          </div>

          <div className="flex items-center justify-between pt-2 border-t border-[#D9E1D7] dark:border-[#26362E] text-xs">
            <span className="text-[#657369] dark:text-[#9AA99E] font-mono">
              Showing {filteredTransactions.length} of {transactions.length} ledger transaction(s)
            </span>
            {(txTypeFilter || txSearch) && (
              <button
                type="button"
                onClick={() => { setTxTypeFilter(''); setTxSearch(''); }}
                className="inline-flex items-center gap-1 text-[#456B1F] dark:text-[#C6F36B] hover:underline font-medium cursor-pointer"
              >
                <RotateCcw className="w-3 h-3" />
                Reset Ledger Filters
              </button>
            )}
          </div>
        </div>
      )}

      {/* Main Content */}
      {isLoading ? (
        <TableSkeleton rows={5} cols={6} />
      ) : activeTab === 'balances' ? (
        filteredBalances.length === 0 ? (
          <EmptyState
            icon={<Boxes className="w-8 h-8 text-[#456B1F] dark:text-[#C6F36B]" />}
            title="No Balances Found"
            description={searchQuery || selectedProduct || selectedWarehouse ? "No inventory balances matched your active filter criteria." : "No inventory balances have been established yet for these filters."}
            actionLabel={canReceive ? 'Record Opening Stock' : undefined}
            onAction={() => {
              if (products[0]) setModalProduct(products[0].id);
              if (warehouses[0]) setModalWarehouse(warehouses[0].id);
              setIsOpeningOpen(true);
            }}
          />
        ) : (
          <Table>
            <TableHead>
              <tr>
                <TableHeader>Product (SKU)</TableHeader>
                <TableHeader>Warehouse</TableHeader>
                <TableHeader>On Hand</TableHeader>
                <TableHeader>Reserved</TableHeader>
                <TableHeader>Available</TableHeader>
                <TableHeader>Last Updated</TableHeader>
              </tr>
            </TableHead>
            <TableBody>
              {filteredBalances.map((b) => {
                const prod = products.find((p) => p.id === b.productId);
                const uom = prod?.baseUom;
                const isLowStock = Boolean(
                  prod?.reorderThreshold && compareDecimals(b.available, prod.reorderThreshold) <= 0
                );
                return (
                  <TableRow key={b.id}>
                    <TableCell className="font-semibold text-[#18231D] dark:text-[#EEF3EA]">
                      <div className="flex items-center gap-2">
                        <span>{getProductName(b.productId)}</span>
                        {isLowStock && <Badge variant="warning">LOW STOCK</Badge>}
                      </div>
                    </TableCell>
                    <TableCell className="font-mono text-[#147C68] dark:text-[#6CD8C0] font-semibold">
                      {getWarehouseName(b.warehouseId)}
                    </TableCell>
                    <TableCell className="font-mono font-bold text-[#18231D] dark:text-[#EEF3EA]">
                      {formatQuantity(b.onHand, uom)}
                    </TableCell>
                    <TableCell className="font-mono font-bold text-amber-600 dark:text-amber-400">
                      {formatQuantity(b.reserved, uom)}
                    </TableCell>
                    <TableCell className="font-mono font-bold text-[#456B1F] dark:text-[#C6F36B]">
                      {formatQuantity(b.available, uom)}
                    </TableCell>
                    <TableCell className="font-mono text-[#8A988E] dark:text-[#6C7D71] text-[11px]">
                      {formatOrgTimestamp(b.updatedAt, currentOrg?.timezone)}
                    </TableCell>
                  </TableRow>
                );
              })}
            </TableBody>
          </Table>
        )
      ) : (
        /* Ledger Transactions Table */
        filteredTransactions.length === 0 ? (
          <EmptyState
            icon={<History className="w-8 h-8" />}
            title="No Ledger Transactions Found"
            description={txTypeFilter || txSearch ? "No ledger transactions matched your filter criteria." : "The immutable inventory transaction ledger is currently empty."}
          />
        ) : (
          <Table>
            <TableHead>
              <tr>
                <TableHeader>Transaction ID</TableHeader>
                <TableHeader>Type</TableHeader>
                <TableHeader>Reference</TableHeader>
                <TableHeader>Notes</TableHeader>
                <TableHeader>Recorded At</TableHeader>
                <TableHeader>Ledger Entries</TableHeader>
              </tr>
            </TableHead>
            <TableBody>
              {filteredTransactions.map((tx) => (
                <TableRow key={tx.id}>
                  <TableCell className="font-mono text-xs text-[#657369] dark:text-[#9AA99E] truncate max-w-[120px]">
                    {tx.id}
                  </TableCell>
                  <TableCell>
                    <Badge variant="info">{tx.transactionType}</Badge>
                  </TableCell>
                  <TableCell className="font-mono text-xs text-[#18231D] dark:text-[#EEF3EA] font-semibold">
                    {tx.referenceType ? `${tx.referenceType}: ${tx.referenceId}` : '—'}
                  </TableCell>
                  <TableCell className="text-xs text-[#657369] dark:text-[#9AA99E] max-w-xs truncate">
                    {tx.notes || '—'}
                  </TableCell>
                  <TableCell className="font-mono text-xs text-[#8A988E] dark:text-[#6C7D71]">
                    {formatOrgTimestamp(tx.createdAt, currentOrg?.timezone)}
                  </TableCell>
                  <TableCell className="font-mono text-xs text-[#18231D] dark:text-[#EEF3EA] font-semibold">
                    {tx.entries ? `${tx.entries.length} deltas` : '0'}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )
      )}

      {/* Receive Modal */}
      <Modal
        isOpen={isReceiveOpen}
        onClose={() => setIsReceiveOpen(false)}
        title="Receive Stock"
        description="Record an incoming purchase or replenishment delivery into a facility."
      >
        <form onSubmit={handleReceiveStock} className="space-y-4">
          <IdempotencyExpiredBanner expired={expiredResource} message={formError} onDismiss={() => setExpiredResource(null)} />
          {formError && !expiredResource && (
            <div className="p-2.5 rounded-lg bg-rose-500/10 border border-rose-500/30 text-rose-600 dark:text-rose-400 text-xs">
              {formError}
            </div>
          )}
          <Select
            label="Product"
            value={modalProduct}
            onChange={(e) => setModalProduct(e.target.value)}
            options={activeProducts.map((p) => ({ value: p.id, label: `${p.sku} — ${p.name} (${p.baseUom || 'UNIT'})` }))}
          />
          <Select
            label="Destination Facility"
            value={modalWarehouse}
            onChange={(e) => setModalWarehouse(e.target.value)}
            options={activeWarehouses.map((w) => ({ value: w.id, label: `${w.code} — ${w.name}` }))}
          />
          <Input
            label={`Quantity to Receive (${selectedModalProduct?.baseUom || 'units'})`}
            type="text"
            inputMode="decimal"
            placeholder={selectedModalProduct?.allowFractional === false ? 'Whole number' : '0.0000'}
            helperText={selectedModalProduct?.allowFractional === false ? 'Whole numbers only for this SKU.' : 'Supports up to 4 decimal places.'}
            value={modalQuantity}
            onChange={(e) => setModalQuantity(e.target.value)}
            required
          />
          <Input
            label="Notes / PO Number"
            placeholder="e.g. PO-2026-904"
            value={modalNotes}
            onChange={(e) => setModalNotes(e.target.value)}
          />
          <div className="flex justify-end gap-2 pt-2">
            <Button type="button" variant="ghost" onClick={() => setIsReceiveOpen(false)}>
              Cancel
            </Button>
            <Button type="submit" isLoading={isSubmitting}>
              Confirm Receipt
            </Button>
          </div>
        </form>
      </Modal>

      {/* Adjust Modal */}
      <Modal
        isOpen={isAdjustOpen}
        onClose={() => setIsAdjustOpen(false)}
        title="Adjust Inventory Stock"
        description="Record manual cycle count correction or damage delta. Mandatory audit reason required."
      >
        <form onSubmit={handleAdjustStock} className="space-y-4">
          <IdempotencyExpiredBanner expired={expiredResource} message={formError} onDismiss={() => setExpiredResource(null)} />
          {formError && !expiredResource && (
            <div className="p-2.5 rounded-lg bg-rose-500/10 border border-rose-500/30 text-rose-600 dark:text-rose-400 text-xs">
              {formError}
            </div>
          )}
          <Select
            label="Product"
            value={modalProduct}
            onChange={(e) => setModalProduct(e.target.value)}
            options={activeProducts.map((p) => ({ value: p.id, label: `${p.sku} — ${p.name} (${p.baseUom || 'UNIT'})` }))}
          />
          <Select
            label="Facility"
            value={modalWarehouse}
            onChange={(e) => setModalWarehouse(e.target.value)}
            options={activeWarehouses.map((w) => ({ value: w.id, label: `${w.code} — ${w.name}` }))}
          />
          <Input
            label={`Delta (${selectedModalProduct?.baseUom || 'units'}: + to add, - to subtract)`}
            type="text"
            inputMode="decimal"
            value={modalDelta}
            onChange={(e) => setModalDelta(e.target.value)}
            required
            helperText={selectedModalProduct?.allowFractional === false ? 'Whole numbers only (e.g. +10 or -5).' : 'Decimal delta supported (e.g. 10.5 or -2.25).'}
          />
          <Input
            label="Mandatory Adjustment Reason"
            placeholder="e.g. Physical cycle count discrepancy verified"
            value={modalReason}
            onChange={(e) => setModalReason(e.target.value)}
            required
          />
          <div className="flex justify-end gap-2 pt-2">
            <Button type="button" variant="ghost" onClick={() => setIsAdjustOpen(false)}>
              Cancel
            </Button>
            <Button type="submit" isLoading={isSubmitting}>
              Apply Adjustment
            </Button>
          </div>
        </form>
      </Modal>

      {/* Opening Balance Modal */}
      <Modal
        isOpen={isOpeningOpen}
        onClose={() => setIsOpeningOpen(false)}
        title="Record Opening Balance"
        description="Initialize baseline inventory balance for an onboarding SKU at a warehouse."
      >
        <form onSubmit={handleOpeningBalance} className="space-y-4">
          <IdempotencyExpiredBanner expired={expiredResource} message={formError} onDismiss={() => setExpiredResource(null)} />
          {formError && !expiredResource && (
            <div className="p-2.5 rounded-lg bg-rose-500/10 border border-rose-500/30 text-rose-600 dark:text-rose-400 text-xs">
              {formError}
            </div>
          )}
          <Select
            label="Product"
            value={modalProduct}
            onChange={(e) => setModalProduct(e.target.value)}
            options={activeProducts.map((p) => ({ value: p.id, label: `${p.sku} — ${p.name} (${p.baseUom || 'UNIT'})` }))}
          />
          <Select
            label="Facility"
            value={modalWarehouse}
            onChange={(e) => setModalWarehouse(e.target.value)}
            options={activeWarehouses.map((w) => ({ value: w.id, label: `${w.code} — ${w.name}` }))}
          />
          <Input
            label={`Initial Quantity (${selectedModalProduct?.baseUom || 'units'})`}
            type="text"
            inputMode="decimal"
            placeholder={selectedModalProduct?.allowFractional === false ? 'Whole number' : '0.0000'}
            value={modalQuantity}
            onChange={(e) => setModalQuantity(e.target.value)}
            required
          />
          <Input
            label="Notes"
            placeholder="e.g. Initial migration baseline"
            value={modalNotes}
            onChange={(e) => setModalNotes(e.target.value)}
          />
          <div className="flex justify-end gap-2 pt-2">
            <Button type="button" variant="ghost" onClick={() => setIsOpeningOpen(false)}>
              Cancel
            </Button>
            <Button type="submit" isLoading={isSubmitting}>
              Record Opening Balance
            </Button>
          </div>
        </form>
      </Modal>
    </div>
  );
};
