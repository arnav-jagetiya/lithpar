import React, { useEffect, useState, useCallback } from 'react';
import { Link, useInRouterContext } from 'react-router-dom';
import { useAuth } from '../../context/AuthContext';
import { useToast } from '../../context/ToastContext';
import {
  listProductsApi,
  createProductApi,
  updateProductApi,
  activateProductApi,
  deactivateProductApi,
} from '../../api/products';
import type { Product } from '../../types/product';
import { Button } from '../../components/common/Button';
import { Input } from '../../components/common/Input';
import { Select } from '../../components/common/Select';
import { Modal } from '../../components/common/Modal';
import { ConfirmDialog } from '../../components/common/ConfirmDialog';
import { Badge } from '../../components/common/Badge';
import { Table, TableHead, TableHeader, TableBody, TableRow, TableCell } from '../../components/common/Table';
import { TableSkeleton } from '../../components/common/Skeleton';
import { EmptyState } from '../../components/common/EmptyState';
import { Package, Plus, Search, Edit2, Ban, X, RotateCcw, Power, AlertTriangle } from 'lucide-react';
import { useDebounce } from '../../hooks/useDebounce';
import { ApiError, isAbortError, type ApiErrorPayload } from '../../api/client';
import {
  formatOrgTimestamp,
  formatQuantity,
  normalizeDecimalString,
  validateDecimalInput,
} from '../../utils/formatters';

const BASE_UOM_OPTIONS = [
  { value: 'UNIT', label: 'UNIT — Unit' },
  { value: 'PCS', label: 'PCS — Pieces' },
  { value: 'BOX', label: 'BOX — Box' },
  { value: 'CARTON', label: 'CARTON — Carton' },
  { value: 'CASE', label: 'CASE — Case' },
  { value: 'PACK', label: 'PACK — Pack' },
  { value: 'KG', label: 'KG — Kilogram' },
  { value: 'G', label: 'G — Gram' },
  { value: 'L', label: 'L — Liter' },
  { value: 'ML', label: 'ML — Milliliter' },
  { value: 'M', label: 'M — Meter' },
];

export const ProductsPage: React.FC = () => {
  const { hasPermission, currentOrg } = useAuth();
  const inRouter = useInRouterContext();
  const toast = useToast();
  const canManage = hasPermission('product:manage');

  const [products, setProducts] = useState<Product[]>([]);
  const [search, setSearch] = useState('');
  const [activeOnly, setActiveOnly] = useState(false);
  const [isLoading, setIsLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  // Modal states
  const [isCreateOpen, setIsCreateOpen] = useState(false);
  const [editingProduct, setEditingProduct] = useState<Product | null>(null);
  const [deactivatingProduct, setDeactivatingProduct] = useState<Product | null>(null);
  const [conflictDetails, setConflictDetails] = useState<{ product: Product; payload: ApiErrorPayload } | null>(null);
  const [isSubmitting, setIsSubmitting] = useState(false);

  // Form states
  const [formSku, setFormSku] = useState('');
  const [formName, setFormName] = useState('');
  const [formDesc, setFormDesc] = useState('');
  const [formBaseUom, setFormBaseUom] = useState('UNIT');
  const [formAllowFractional, setFormAllowFractional] = useState(false);
  const [formReorderThreshold, setFormReorderThreshold] = useState('');
  const [formError, setFormError] = useState<string | null>(null);

  const debouncedSearch = useDebounce(search, 300);

  const fetchProducts = useCallback(async (signal?: AbortSignal) => {
    setIsLoading(true);
    setError(null);
    try {
      const data = await listProductsApi(debouncedSearch.trim() || undefined, activeOnly, signal);
      if (!signal?.aborted) {
        setProducts(data);
        setError(null);
      }
    } catch (err: unknown) {
      if (isAbortError(err)) return;
      if (!signal?.aborted && err instanceof Error) setError(err.message);
    } finally {
      if (!signal?.aborted) {
        setIsLoading(false);
      }
    }
  }, [debouncedSearch, activeOnly]);

  useEffect(() => {
    const controller = new AbortController();
    const run = async () => {
      try {
        await fetchProducts(controller.signal);
      } catch (err: unknown) {
        if (isAbortError(err)) return;
      }
    };
    void run();
    return () => controller.abort();
  }, [fetchProducts]);

  const handleCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    setFormError(null);
    let normalizedThreshold: string | null = null;
    if (formReorderThreshold.trim()) {
      const thresholdErr = validateDecimalInput(formReorderThreshold, {
        allowFractional: formAllowFractional,
        allowNegative: false,
        allowZero: true,
        fieldName: 'Reorder threshold',
      });
      if (thresholdErr) {
        setFormError(thresholdErr);
        return;
      }
      normalizedThreshold = normalizeDecimalString(formReorderThreshold);
    }

    setIsSubmitting(true);
    try {
      await createProductApi({
        sku: formSku.trim(),
        name: formName.trim(),
        description: formDesc.trim() || undefined,
        baseUom: formBaseUom.trim().toUpperCase() || 'UNIT',
        allowFractional: formAllowFractional,
        reorderThreshold: normalizedThreshold,
      });
      setIsCreateOpen(false);
      resetForm();
      toast.success('Product created', `SKU ${formSku.trim()} was successfully added to catalog.`);
      setIsLoading(true);
      await fetchProducts();
    } catch (err: unknown) {
      if (err instanceof Error) setFormError(err.message);
    } finally {
      setIsSubmitting(false);
    }
  };

  const handleUpdate = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!editingProduct) return;
    setFormError(null);
    let normalizedThreshold: string | null = null;
    if (formReorderThreshold.trim()) {
      const thresholdErr = validateDecimalInput(formReorderThreshold, {
        allowFractional: formAllowFractional,
        allowNegative: false,
        allowZero: true,
        fieldName: 'Reorder threshold',
      });
      if (thresholdErr) {
        setFormError(thresholdErr);
        return;
      }
      normalizedThreshold = normalizeDecimalString(formReorderThreshold);
    }

    setIsSubmitting(true);
    try {
      await updateProductApi(editingProduct.id, {
        name: formName.trim(),
        description: formDesc.trim() || undefined,
        baseUom: formBaseUom.trim().toUpperCase() || editingProduct.baseUom || 'UNIT',
        allowFractional: formAllowFractional,
        reorderThreshold: normalizedThreshold,
      });
      toast.success('Product updated', `Product ${editingProduct.sku} has been updated.`);
      setEditingProduct(null);
      resetForm();
      setIsLoading(true);
      await fetchProducts();
    } catch (err: unknown) {
      if (err instanceof ApiError && err.payload?.code === 'PRODUCT_UOM_IMMUTABLE') {
        setFormError(
          `UOM Lock Conflict: ${err.message} Revert Base UOM (${editingProduct.baseUom}) and fractional mode to save description/threshold changes.`
        );
      } else if (err instanceof Error) {
        setFormError(err.message);
      }
    } finally {
      setIsSubmitting(false);
    }
  };

  const handleActivate = async (p: Product) => {
    setIsSubmitting(true);
    try {
      await activateProductApi(p.id);
      toast.success('Product activated', `SKU ${p.sku} is now active.`);
      setIsLoading(true);
      await fetchProducts();
    } catch (err: unknown) {
      if (err instanceof Error) toast.error('Activation failed', err.message);
    } finally {
      setIsSubmitting(false);
    }
  };

  const confirmDeactivate = async () => {
    if (!deactivatingProduct) return;
    setIsSubmitting(true);
    try {
      await deactivateProductApi(deactivatingProduct.id);
      toast.success('Product deactivated', `SKU ${deactivatingProduct.sku} is now inactive.`);
      setDeactivatingProduct(null);
      setConflictDetails(null);
      setIsLoading(true);
      await fetchProducts();
    } catch (err: unknown) {
      if (err instanceof ApiError && err.status === 409 && err.payload) {
        setConflictDetails({ product: deactivatingProduct, payload: err.payload });
        setDeactivatingProduct(null);
      } else if (err instanceof Error) {
        toast.error('Deactivation failed', err.message);
      }
    } finally {
      setIsSubmitting(false);
    }
  };

  const openEdit = (p: Product) => {
    setEditingProduct(p);
    setFormName(p.name);
    setFormDesc(p.description || '');
    setFormBaseUom(p.baseUom || 'UNIT');
    setFormAllowFractional(Boolean(p.allowFractional));
    setFormReorderThreshold(p.reorderThreshold ?? '');
    setFormError(null);
  };

  const resetForm = () => {
    setFormSku('');
    setFormName('');
    setFormDesc('');
    setFormBaseUom('UNIT');
    setFormAllowFractional(false);
    setFormReorderThreshold('');
    setFormError(null);
  };

  return (
    <div className="space-y-6">
      {/* Header */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4">
        <div>
          <h1 className="text-xl sm:text-2xl font-bold text-slate-900 dark:text-white tracking-tight">Product Catalog</h1>
          <p className="text-xs text-slate-500 dark:text-slate-400 mt-1">
            Maintain normalized SKU catalog items, unit pricing, and status.
          </p>
        </div>

        {canManage && (
          <Button
            onClick={() => {
              resetForm();
              setIsCreateOpen(true);
            }}
            icon={<Plus className="w-4 h-4" />}
          >
            Create Product
          </Button>
        )}
      </div>

      {error && (
        <div className="p-3 bg-rose-50 dark:bg-rose-500/10 border border-rose-300 dark:border-rose-500/20 text-rose-700 dark:text-rose-400 text-xs rounded-lg flex items-center justify-between">
          <span>{error}</span>
          <button
            type="button"
            onClick={() => void fetchProducts()}
            className="inline-flex items-center gap-1 font-medium underline hover:opacity-80 cursor-pointer"
          >
            <RotateCcw className="w-3 h-3" /> Retry
          </button>
        </div>
      )}

      {/* Filter Bar */}
      <div className="flex flex-col sm:flex-row items-center justify-between gap-4 bg-white dark:bg-[#111A17] p-3.5 rounded-xl border border-[#D9E1D7] dark:border-[#26362E] shadow-xs">
        <div className="relative w-full sm:w-80">
          <label htmlFor="product-search" className="sr-only">Search products by SKU or name</label>
          <Search className="w-4 h-4 text-[#8A988E] dark:text-[#6C7D71] absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none" />
          <input
            id="product-search"
            type="text"
            placeholder="Filter by SKU or name..."
            value={search}
            onChange={(e) => {
              setSearch(e.target.value);
            }}
            className="w-full bg-[#F9FAF7] dark:bg-[#16221E] text-xs text-[#18231D] dark:text-[#EEF3EA] caret-[#18231D] dark:caret-[#EEF3EA] rounded-lg pl-9 pr-8 py-2 border border-[#D9E1D7] dark:border-[#26362E] outline-none focus:border-[#456B1F] dark:focus:border-[#C6F36B] focus:ring-2 focus:ring-[#456B1F]/20 dark:focus:ring-[#C6F36B]/20 transition-colors"
          />
          {search && (
            <button
              type="button"
              onClick={() => {
                setSearch('');
              }}
              className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[#8A988E] hover:text-[#18231D] dark:hover:text-[#EEF3EA] p-0.5 rounded cursor-pointer"
              title="Clear search"
            >
              <X className="w-3.5 h-3.5" />
            </button>
          )}
        </div>

        <div className="flex items-center gap-4 self-start sm:self-auto">
          <label className="flex items-center gap-2 text-xs text-[#657369] dark:text-[#9AA99E] cursor-pointer select-none font-medium">
            <input
              type="checkbox"
              checked={activeOnly}
              onChange={(e) => {
                setActiveOnly(e.target.checked);
              }}
              className="rounded border-[#D9E1D7] dark:border-[#26362E] bg-white dark:bg-[#111A17] text-[#456B1F] dark:text-[#C6F36B] focus:ring-0 cursor-pointer"
            />
            Show Active Only
          </label>

          {(search || activeOnly) && (
            <button
              type="button"
              onClick={() => {
                setSearch('');
                setActiveOnly(false);
              }}
              className="inline-flex items-center gap-1 text-xs text-[#456B1F] dark:text-[#C6F36B] hover:underline font-medium cursor-pointer"
            >
              <RotateCcw className="w-3 h-3" />
              Reset Filters
            </button>
          )}
        </div>
      </div>

      {/* Product Table */}
      {isLoading ? (
        <TableSkeleton rows={5} columns={6} />
      ) : products.length === 0 ? (
        <EmptyState
          icon={<Package className="w-8 h-8 text-[#456B1F] dark:text-[#C6F36B]" />}
          title="No Products Found"
          description={search ? 'No products matched your search filter.' : 'Your product catalog is currently empty.'}
          actionLabel={canManage && !search ? 'Add First Product' : undefined}
          onAction={() => {
            resetForm();
            setIsCreateOpen(true);
          }}
        />
      ) : (
        <Table>
          <TableHead>
            <tr>
              <TableHeader>SKU Code</TableHeader>
              <TableHeader>Product Name</TableHeader>
              <TableHeader>Unit & Rules</TableHeader>
              <TableHeader>Reorder Alert</TableHeader>
              <TableHeader>Status</TableHeader>
              <TableHeader>Created</TableHeader>
              {canManage && <TableHeader className="text-right">Actions</TableHeader>}
            </tr>
          </TableHead>
          <TableBody>
            {products.map((p) => (
              <TableRow key={p.id}>
                <TableCell className="font-mono font-bold text-[#456B1F] dark:text-[#C6F36B]">{p.sku}</TableCell>
                <TableCell>
                  <p className="font-semibold text-[#18231D] dark:text-[#EEF3EA]">{p.name}</p>
                  {p.description && <p className="text-[11px] text-[#657369] dark:text-[#9AA99E] truncate max-w-sm">{p.description}</p>}
                </TableCell>
                <TableCell className="font-mono text-xs">
                  <div className="flex items-center gap-1.5">
                    <Badge variant="info">{p.baseUom || 'UNIT'}</Badge>
                    <span className="text-[10px] text-[#657369] dark:text-[#9AA99E]">
                      {p.allowFractional ? 'Fractional' : 'Whole'}
                    </span>
                  </div>
                </TableCell>
                <TableCell className="font-mono text-xs text-[#657369] dark:text-[#9AA99E]">
                  {p.reorderThreshold ? formatQuantity(p.reorderThreshold, p.baseUom || 'UNIT') : '—'}
                </TableCell>
                <TableCell>
                  {p.active ? (
                    <Badge variant="success" dot>ACTIVE</Badge>
                  ) : (
                    <Badge variant="neutral">INACTIVE</Badge>
                  )}
                </TableCell>
                <TableCell className="font-mono text-[#657369] dark:text-[#9AA99E]">
                  {formatOrgTimestamp(p.createdAt, currentOrg?.timezone, { dateOnly: true })}
                </TableCell>
                {canManage && (
                  <TableCell className="text-right space-x-2">
                    <button
                      onClick={() => openEdit(p)}
                      title="Edit Product"
                      className="p-1.5 rounded-lg bg-[#E9EEE6] hover:bg-[#DEE5DA] dark:bg-[#16221E] dark:hover:bg-[#1B2922] text-[#657369] dark:text-[#9AA99E] hover:text-[#456B1F] dark:hover:text-[#C6F36B] border border-[#D9E1D7] dark:border-[#26362E] transition-colors cursor-pointer"
                    >
                      <Edit2 className="w-3.5 h-3.5" />
                    </button>
                    {p.active ? (
                      <button
                        onClick={() => setDeactivatingProduct(p)}
                        title="Deactivate Product"
                        className="p-1.5 rounded-lg bg-[#E9EEE6] hover:bg-rose-50 dark:bg-[#16221E] dark:hover:bg-rose-950/20 text-[#657369] dark:text-[#9AA99E] hover:text-rose-600 dark:hover:text-rose-400 border border-[#D9E1D7] dark:border-[#26362E] transition-colors cursor-pointer"
                      >
                        <Ban className="w-3.5 h-3.5" />
                      </button>
                    ) : (
                      <button
                        onClick={() => void handleActivate(p)}
                        title="Activate Product"
                        className="p-1.5 rounded-lg bg-[#E9EEE6] hover:bg-[#DEE5DA] dark:bg-[#16221E] dark:hover:bg-[#1B2922] text-[#657369] dark:text-[#9AA99E] hover:text-[#147C68] dark:hover:text-[#6CD8C0] border border-[#D9E1D7] dark:border-[#26362E] transition-colors cursor-pointer"
                      >
                        <Power className="w-3.5 h-3.5" />
                      </button>
                    )}
                  </TableCell>
                )}
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}

      {/* Create Modal */}
      <Modal
        isOpen={isCreateOpen}
        onClose={() => setIsCreateOpen(false)}
        title="Create Catalog Product"
        description="Add a new SKU to the organization's product catalog."
      >
        <form onSubmit={handleCreate} className="space-y-4">
          {formError && (
            <div className="p-2.5 rounded-lg bg-rose-50 dark:bg-rose-500/10 border border-rose-300 dark:border-rose-500/30 text-rose-700 dark:text-rose-400 text-xs">
              {formError}
            </div>
          )}
          <Input
            label="SKU Code"
            placeholder="e.g. SKU-PROD-001"
            value={formSku}
            onChange={(e) => setFormSku(e.target.value)}
            required
          />
          <Input
            label="Product Name"
            placeholder="e.g. Industrial Valve Assembly"
            value={formName}
            onChange={(e) => setFormName(e.target.value)}
            required
          />
          <Input
            label="Description (Optional)"
            placeholder="Specification and physical details"
            value={formDesc}
            onChange={(e) => setFormDesc(e.target.value)}
          />
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
            <Select
              label="Base Unit of Measure (UOM)"
              value={formBaseUom}
              onChange={(e) => setFormBaseUom(e.target.value)}
              options={
                BASE_UOM_OPTIONS.some((o) => o.value === formBaseUom)
                  ? BASE_UOM_OPTIONS
                  : [{ value: formBaseUom, label: formBaseUom }, ...BASE_UOM_OPTIONS]
              }
            />
            <Input
              label="Reorder Threshold (Optional)"
              type="text"
              inputMode="decimal"
              placeholder={formAllowFractional ? 'e.g. 25.5' : 'e.g. 25'}
              value={formReorderThreshold}
              onChange={(e) => setFormReorderThreshold(e.target.value)}
            />
          </div>
          <label className="flex items-center gap-2 text-xs text-[#657369] dark:text-[#9AA99E] cursor-pointer select-none">
            <input
              type="checkbox"
              checked={formAllowFractional}
              onChange={(e) => setFormAllowFractional(e.target.checked)}
              className="rounded border-[#D9E1D7] dark:border-[#26362E] text-[#456B1F] dark:text-[#C6F36B]"
            />
            Allow fractional decimal quantities (up to 4 decimal places)
          </label>
          <div className="flex justify-end gap-2 pt-2">
            <Button type="button" variant="ghost" onClick={() => setIsCreateOpen(false)}>
              Cancel
            </Button>
            <Button type="submit" isLoading={isSubmitting}>
              Create Product
            </Button>
          </div>
        </form>
      </Modal>

      {/* Edit Modal */}
      <Modal
        isOpen={!!editingProduct}
        onClose={() => setEditingProduct(null)}
        title="Update Product"
        description={`Modify properties for ${editingProduct?.sku}`}
      >
        <form onSubmit={handleUpdate} className="space-y-4">
          {formError && (
            <div className="p-2.5 rounded-lg bg-rose-50 dark:bg-rose-500/10 border border-rose-300 dark:border-rose-500/30 text-rose-700 dark:text-rose-400 text-xs">
              {formError}
            </div>
          )}
          <Input
            label="Product Name"
            value={formName}
            onChange={(e) => setFormName(e.target.value)}
            required
          />
          <Input
            label="Description (Optional)"
            value={formDesc}
            onChange={(e) => setFormDesc(e.target.value)}
          />
          {editingProduct?.hasUsageHistory && (
            <div className="p-2.5 rounded-lg bg-amber-50 dark:bg-amber-500/10 border border-amber-300 dark:border-amber-500/30 text-amber-800 dark:text-amber-300 text-xs">
              Base UOM and fractional quantity mode are locked because this SKU already has usage history in inventory, ledger, transfers, or orders. Name, description, and reorder threshold remain editable.
            </div>
          )}
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
            <Select
              label="Base Unit of Measure (UOM)"
              value={formBaseUom}
              disabled={Boolean(editingProduct?.hasUsageHistory)}
              onChange={(e) => setFormBaseUom(e.target.value)}
              options={
                BASE_UOM_OPTIONS.some((o) => o.value === formBaseUom)
                  ? BASE_UOM_OPTIONS
                  : [{ value: formBaseUom, label: formBaseUom }, ...BASE_UOM_OPTIONS]
              }
            />
            <Input
              label="Reorder Threshold (Optional)"
              type="text"
              inputMode="decimal"
              placeholder={formAllowFractional ? 'e.g. 25.5' : 'e.g. 25'}
              value={formReorderThreshold}
              onChange={(e) => setFormReorderThreshold(e.target.value)}
            />
          </div>
          <label
            className={`flex items-center gap-2 text-xs text-[#657369] dark:text-[#9AA99E] select-none ${
              editingProduct?.hasUsageHistory ? 'opacity-60 cursor-not-allowed' : 'cursor-pointer'
            }`}
          >
            <input
              type="checkbox"
              checked={formAllowFractional}
              disabled={Boolean(editingProduct?.hasUsageHistory)}
              onChange={(e) => setFormAllowFractional(e.target.checked)}
              className="rounded border-[#D9E1D7] dark:border-[#26362E] text-[#456B1F] dark:text-[#C6F36B] disabled:cursor-not-allowed"
            />
            Allow fractional decimal quantities (immutable once ledger/order history exists)
          </label>
          <div className="flex justify-end gap-2 pt-2">
            <Button type="button" variant="ghost" onClick={() => setEditingProduct(null)}>
              Cancel
            </Button>
            <Button type="submit" isLoading={isSubmitting}>
              Save Changes
            </Button>
          </div>
        </form>
      </Modal>

      {/* Deactivation Confirmation Dialog */}
      <ConfirmDialog
        isOpen={!!deactivatingProduct}
        onClose={() => setDeactivatingProduct(null)}
        onConfirm={confirmDeactivate}
        title="Deactivate Product"
        message={`Are you sure you want to deactivate SKU "${deactivatingProduct?.sku}"? Inactive products cannot be used on new orders or inventory receipts.`}
        confirmLabel="Deactivate"
        variant="danger"
        isLoading={isSubmitting}
      />

      {/* Deactivation Conflict Remediation Modal */}
      <Modal
        isOpen={!!conflictDetails}
        onClose={() => setConflictDetails(null)}
        title="Cannot Deactivate Product"
        description={`SKU ${conflictDetails?.product.sku} is locked by active inventory or pending orders.`}
      >
        {conflictDetails && (
          <div className="space-y-4 text-xs">
            <div className="p-3 rounded-xl bg-amber-500/10 border border-amber-500/30 text-amber-800 dark:text-amber-300 flex items-start gap-2.5">
              <AlertTriangle className="w-4 h-4 shrink-0 mt-0.5" />
              <div className="space-y-1">
                <p className="font-semibold">{conflictDetails.payload.message}</p>
                {conflictDetails.payload.code === 'PRODUCT_HAS_ACTIVE_STOCK' && conflictDetails.payload.details && (
                  <p className="font-mono text-[11px]">
                    On-Hand: {formatQuantity(String(conflictDetails.payload.details.totalOnHand ?? '0'), conflictDetails.product.baseUom)} · Reserved:{' '}
                    {formatQuantity(String(conflictDetails.payload.details.totalReserved ?? '0'), conflictDetails.product.baseUom)}
                  </p>
                )}
                {conflictDetails.payload.code === 'PRODUCT_HAS_PENDING_ORDERS' && conflictDetails.payload.details && (
                  <p className="font-mono text-[11px]">
                    Blocking pending orders: {String(conflictDetails.payload.details.blockingOrderCount ?? '—')}
                  </p>
                )}
              </div>
            </div>
            <div className="flex flex-wrap justify-end gap-2 pt-2">
              {inRouter && conflictDetails.payload.code === 'PRODUCT_HAS_ACTIVE_STOCK' && (
                <Link to="/app/inventory" onClick={() => setConflictDetails(null)}>
                  <Button variant="primary" size="sm">Inspect Inventory Balances</Button>
                </Link>
              )}
              {inRouter && conflictDetails.payload.code === 'PRODUCT_HAS_PENDING_ORDERS' && (
                <Link to="/app/orders" onClick={() => setConflictDetails(null)}>
                  <Button variant="primary" size="sm">Review Pending Orders</Button>
                </Link>
              )}
              <Button variant="ghost" size="sm" onClick={() => setConflictDetails(null)}>Close</Button>
            </div>
          </div>
        )}
      </Modal>
    </div>
  );
};
