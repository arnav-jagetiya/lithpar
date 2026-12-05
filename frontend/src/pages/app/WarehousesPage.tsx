import React, { useEffect, useState, useCallback } from 'react';
import { Link, useInRouterContext } from 'react-router-dom';
import { useAuth } from '../../context/AuthContext';
import { useToast } from '../../context/ToastContext';
import {
  listWarehousesApi,
  createWarehouseApi,
  updateWarehouseApi,
  activateWarehouseApi,
  deactivateWarehouseApi,
} from '../../api/warehouses';
import type { Warehouse as WarehouseType } from '../../types/warehouse';
import { Button } from '../../components/common/Button';
import { Input } from '../../components/common/Input';
import { Modal } from '../../components/common/Modal';
import { ConfirmDialog } from '../../components/common/ConfirmDialog';
import { Badge } from '../../components/common/Badge';
import { Table, TableHead, TableHeader, TableBody, TableRow, TableCell } from '../../components/common/Table';
import { TableSkeleton } from '../../components/common/Skeleton';
import { EmptyState } from '../../components/common/EmptyState';
import { Warehouse, Plus, Search, Edit2, Ban, X, RotateCcw, Power, AlertTriangle } from 'lucide-react';
import { useDebounce } from '../../hooks/useDebounce';
import { ApiError, isAbortError, type ApiErrorPayload } from '../../api/client';
import { formatOrgTimestamp, formatQuantity } from '../../utils/formatters';

export const WarehousesPage: React.FC = () => {
  const { hasPermission, currentOrg } = useAuth();
  const inRouter = useInRouterContext();
  const toast = useToast();
  const canManage = hasPermission('warehouse:manage');

  const [warehouses, setWarehouses] = useState<WarehouseType[]>([]);
  const [search, setSearch] = useState('');
  const [activeOnly, setActiveOnly] = useState(false);
  const [isLoading, setIsLoading] = useState(true);

  // Modal states
  const [isCreateOpen, setIsCreateOpen] = useState(false);
  const [editingWarehouse, setEditingWarehouse] = useState<WarehouseType | null>(null);
  const [deactivatingWarehouse, setDeactivatingWarehouse] = useState<WarehouseType | null>(null);
  const [conflictDetails, setConflictDetails] = useState<{ warehouse: WarehouseType; payload: ApiErrorPayload } | null>(null);
  const [isSubmitting, setIsSubmitting] = useState(false);

  // Form states
  const [formCode, setFormCode] = useState('');
  const [formName, setFormName] = useState('');
  const [formLocation, setFormLocation] = useState('');
  const [formPriority, setFormPriority] = useState('1');
  const [formError, setFormError] = useState<string | null>(null);

  const debouncedSearch = useDebounce(search, 300);

  const fetchWarehouses = useCallback(async (signal?: AbortSignal) => {
    setIsLoading(true);
    try {
      const data = await listWarehousesApi(debouncedSearch.trim() || undefined, activeOnly, signal);
      if (!signal?.aborted) {
        setWarehouses(data);
      }
    } catch (err: unknown) {
      if (isAbortError(err)) return;
      if (!signal?.aborted && err instanceof Error) toast.error('Failed to load warehouses', err.message);
    } finally {
      if (!signal?.aborted) {
        setIsLoading(false);
      }
    }
  }, [debouncedSearch, activeOnly, toast]);

  useEffect(() => {
    const controller = new AbortController();
    const run = async () => {
      try {
        await fetchWarehouses(controller.signal);
      } catch (err: unknown) {
        if (isAbortError(err)) return;
      }
    };
    void run();
    return () => controller.abort();
  }, [fetchWarehouses]);

  const handleCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    setFormError(null);
    setIsSubmitting(true);
    try {
      await createWarehouseApi({
        code: formCode.trim().toUpperCase(),
        name: formName.trim(),
        location: formLocation.trim() || undefined,
        priority: parseInt(formPriority, 10) || 1,
      });
      setIsCreateOpen(false);
      resetForm();
      toast.success('Warehouse created', `Facility ${formCode.trim().toUpperCase()} added.`);
      setIsLoading(true);
      await fetchWarehouses();
    } catch (err: unknown) {
      if (err instanceof Error) setFormError(err.message);
    } finally {
      setIsSubmitting(false);
    }
  };

  const handleUpdate = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!editingWarehouse) return;
    setFormError(null);
    setIsSubmitting(true);
    try {
      await updateWarehouseApi(editingWarehouse.id, {
        name: formName.trim(),
        location: formLocation.trim() || undefined,
        priority: parseInt(formPriority, 10) || 1,
      });
      toast.success('Warehouse updated', `Facility ${editingWarehouse.code} updated.`);
      setEditingWarehouse(null);
      resetForm();
      setIsLoading(true);
      await fetchWarehouses();
    } catch (err: unknown) {
      if (err instanceof Error) setFormError(err.message);
    } finally {
      setIsSubmitting(false);
    }
  };

  const handleActivate = async (w: WarehouseType) => {
    setIsSubmitting(true);
    try {
      await activateWarehouseApi(w.id);
      toast.success('Warehouse activated', `Facility ${w.code} is now active.`);
      setIsLoading(true);
      await fetchWarehouses();
    } catch (err: unknown) {
      if (err instanceof Error) toast.error('Activation failed', err.message);
    } finally {
      setIsSubmitting(false);
    }
  };

  const confirmDeactivate = async () => {
    if (!deactivatingWarehouse) return;
    setIsSubmitting(true);
    try {
      await deactivateWarehouseApi(deactivatingWarehouse.id);
      toast.success('Warehouse deactivated', `Facility ${deactivatingWarehouse.code} is now inactive.`);
      setDeactivatingWarehouse(null);
      setConflictDetails(null);
      setIsLoading(true);
      await fetchWarehouses();
    } catch (err: unknown) {
      if (err instanceof ApiError && err.status === 409 && err.payload) {
        setConflictDetails({ warehouse: deactivatingWarehouse, payload: err.payload });
        setDeactivatingWarehouse(null);
      } else if (err instanceof Error) {
        toast.error('Deactivation failed', err.message);
      }
    } finally {
      setIsSubmitting(false);
    }
  };

  const openEdit = (w: WarehouseType) => {
    setEditingWarehouse(w);
    setFormName(w.name);
    setFormLocation(w.location || '');
    setFormPriority(w.priority.toString());
    setFormError(null);
  };

  const resetForm = () => {
    setFormCode('');
    setFormName('');
    setFormLocation('');
    setFormPriority('1');
    setFormError(null);
  };

  return (
    <div className="space-y-6">
      {/* Header */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4">
        <div>
          <h1 className="text-xl sm:text-2xl font-bold text-slate-900 dark:text-white tracking-tight">Warehouse Facilities</h1>
          <p className="text-xs text-slate-500 dark:text-slate-400 mt-1">
            Manage fulfillment centers, distribution hubs, and allocation priorities.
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
            Create Facility
          </Button>
        )}
      </div>

      {/* Filter Bar */}
      <div className="flex flex-col sm:flex-row items-center justify-between gap-4 bg-white dark:bg-[#111A17] p-3.5 rounded-xl border border-[#D9E1D7] dark:border-[#26362E] shadow-xs">
        <div className="relative w-full sm:w-80">
          <label htmlFor="warehouse-search" className="sr-only">Search facilities by code or name</label>
          <Search className="w-4 h-4 text-[#8A988E] dark:text-[#6C7D71] absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none" />
          <input
            id="warehouse-search"
            type="text"
            placeholder="Filter by code or name..."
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

      {/* Table */}
      {isLoading ? (
        <TableSkeleton rows={4} columns={6} />
      ) : warehouses.length === 0 ? (
        <EmptyState
          icon={<Warehouse className="w-8 h-8 text-[#456B1F] dark:text-[#C6F36B]" />}
          title="No Facilities Found"
          description={search ? 'No warehouses matched your search criteria.' : 'No warehouse facilities configured.'}
          actionLabel={canManage && !search ? 'Add Facility' : undefined}
          onAction={() => {
            resetForm();
            setIsCreateOpen(true);
          }}
        />
      ) : (
        <Table>
          <TableHead>
            <tr>
              <TableHeader>Facility Code</TableHeader>
              <TableHeader>Facility Name</TableHeader>
              <TableHeader>Location</TableHeader>
              <TableHeader>Allocation Priority</TableHeader>
              <TableHeader>Status</TableHeader>
              <TableHeader>Created</TableHeader>
              {canManage && <TableHeader className="text-right">Actions</TableHeader>}
            </tr>
          </TableHead>
          <TableBody>
            {warehouses.map((w) => (
              <TableRow key={w.id}>
                <TableCell className="font-mono font-bold text-[#456B1F] dark:text-[#C6F36B]">{w.code}</TableCell>
                <TableCell className="font-semibold text-[#18231D] dark:text-[#EEF3EA]">{w.name}</TableCell>
                <TableCell className="text-xs text-[#657369] dark:text-[#9AA99E]">{w.location || '—'}</TableCell>
                <TableCell className="font-mono">
                  <span className="px-2 py-0.5 rounded bg-[#E9EEE6] dark:bg-[#16221E] border border-[#D9E1D7] dark:border-[#26362E] text-xs font-semibold text-[#147C68] dark:text-[#6CD8C0]">
                    Tier {w.priority}
                  </span>
                </TableCell>
                <TableCell>
                  {w.active ? (
                    <Badge variant="success" dot>ACTIVE</Badge>
                  ) : (
                    <Badge variant="neutral">INACTIVE</Badge>
                  )}
                </TableCell>
                <TableCell className="font-mono text-[#657369] dark:text-[#9AA99E]">
                  {formatOrgTimestamp(w.createdAt, currentOrg?.timezone, { dateOnly: true })}
                </TableCell>
                {canManage && (
                  <TableCell className="text-right space-x-2">
                    <button
                      onClick={() => openEdit(w)}
                      title="Edit Facility"
                      className="p-1.5 rounded-lg bg-[#E9EEE6] hover:bg-[#DEE5DA] dark:bg-[#16221E] dark:hover:bg-[#1B2922] text-[#657369] dark:text-[#9AA99E] hover:text-[#456B1F] dark:hover:text-[#C6F36B] border border-[#D9E1D7] dark:border-[#26362E] transition-colors cursor-pointer"
                    >
                      <Edit2 className="w-3.5 h-3.5" />
                    </button>
                    {w.active ? (
                      <button
                        onClick={() => setDeactivatingWarehouse(w)}
                        title="Deactivate Facility"
                        className="p-1.5 rounded-lg bg-[#E9EEE6] hover:bg-rose-50 dark:bg-[#16221E] dark:hover:bg-rose-950/20 text-[#657369] dark:text-[#9AA99E] hover:text-rose-600 dark:hover:text-rose-400 border border-[#D9E1D7] dark:border-[#26362E] transition-colors cursor-pointer"
                      >
                        <Ban className="w-3.5 h-3.5" />
                      </button>
                    ) : (
                      <button
                        onClick={() => void handleActivate(w)}
                        title="Activate Facility"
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
        title="Add Facility"
        description="Configure a new warehouse fulfillment center."
      >
        <form onSubmit={handleCreate} className="space-y-4">
          {formError && (
            <div className="p-2.5 rounded-lg bg-rose-50 dark:bg-rose-500/10 border border-rose-300 dark:border-rose-500/30 text-rose-700 dark:text-rose-400 text-xs">
              {formError}
            </div>
          )}
          <Input
            label="Facility Code"
            placeholder="e.g. WH-EAST-01"
            value={formCode}
            onChange={(e) => setFormCode(e.target.value.toUpperCase())}
            required
          />
          <Input
            label="Facility Name"
            placeholder="e.g. Eastern Regional Distribution Hub"
            value={formName}
            onChange={(e) => setFormName(e.target.value)}
            required
          />
          <Input
            label="Location (Optional)"
            placeholder="e.g. Mumbai West Logistics Park"
            value={formLocation}
            onChange={(e) => setFormLocation(e.target.value)}
          />
          <Input
            label="Allocation Priority (Lower integer = higher priority)"
            type="number"
            min="1"
            value={formPriority}
            onChange={(e) => setFormPriority(e.target.value)}
            required
          />
          <div className="flex justify-end gap-2 pt-2">
            <Button type="button" variant="ghost" onClick={() => setIsCreateOpen(false)}>
              Cancel
            </Button>
            <Button type="submit" isLoading={isSubmitting}>
              Add Facility
            </Button>
          </div>
        </form>
      </Modal>

      {/* Edit Modal */}
      <Modal
        isOpen={!!editingWarehouse}
        onClose={() => setEditingWarehouse(null)}
        title="Update Facility"
        description={`Modify settings for ${editingWarehouse?.code}`}
      >
        <form onSubmit={handleUpdate} className="space-y-4">
          {formError && (
            <div className="p-2.5 rounded-lg bg-rose-50 dark:bg-rose-500/10 border border-rose-300 dark:border-rose-500/30 text-rose-700 dark:text-rose-400 text-xs">
              {formError}
            </div>
          )}
          <Input
            label="Facility Name"
            value={formName}
            onChange={(e) => setFormName(e.target.value)}
            required
          />
          <Input
            label="Location (Optional)"
            value={formLocation}
            onChange={(e) => setFormLocation(e.target.value)}
          />
          <Input
            label="Allocation Priority"
            type="number"
            min="1"
            value={formPriority}
            onChange={(e) => setFormPriority(e.target.value)}
            required
          />
          <div className="flex justify-end gap-2 pt-2">
            <Button type="button" variant="ghost" onClick={() => setEditingWarehouse(null)}>
              Cancel
            </Button>
            <Button type="submit" isLoading={isSubmitting}>
              Save Changes
            </Button>
          </div>
        </form>
      </Modal>

      {/* Deactivate Confirmation Dialog */}
      <ConfirmDialog
        isOpen={!!deactivatingWarehouse}
        onClose={() => setDeactivatingWarehouse(null)}
        onConfirm={confirmDeactivate}
        title="Deactivate Warehouse Facility"
        message={`Are you sure you want to deactivate facility "${deactivatingWarehouse?.code}"? Inactive warehouses cannot fulfill orders, accept stock receipts, or execute transfers.`}
        confirmLabel="Deactivate"
        variant="danger"
        isLoading={isSubmitting}
      />

      {/* Deactivation Conflict Remediation Modal */}
      <Modal
        isOpen={!!conflictDetails}
        onClose={() => setConflictDetails(null)}
        title="Cannot Deactivate Warehouse"
        description={`Facility ${conflictDetails?.warehouse.code} still holds active inventory commitments.`}
      >
        {conflictDetails && (
          <div className="space-y-4 text-xs">
            <div className="p-3 rounded-xl bg-amber-500/10 border border-amber-500/30 text-amber-800 dark:text-amber-300 flex items-start gap-2.5">
              <AlertTriangle className="w-4 h-4 shrink-0 mt-0.5" />
              <div className="space-y-1">
                <p className="font-semibold">{conflictDetails.payload.message}</p>
                {conflictDetails.payload.details && (
                  <p className="font-mono text-[11px]">
                    SKUs: {String(conflictDetails.payload.details.affectedSkuCount ?? '—')} · On-Hand:{' '}
                    {formatQuantity(String(conflictDetails.payload.details.totalOnHand ?? '0'))} · Reserved:{' '}
                    {formatQuantity(String(conflictDetails.payload.details.totalReserved ?? '0'))}
                  </p>
                )}
              </div>
            </div>
            <p className="text-[#657369] dark:text-[#9AA99E]">
              Release active reservations or transfer remaining stock to another facility before deactivating this warehouse.
            </p>
            <div className="flex flex-wrap justify-end gap-2 pt-2">
              {inRouter && (
                <>
                  <Link to="/app/inventory" onClick={() => setConflictDetails(null)}>
                    <Button variant="outline" size="sm">Inspect Balances</Button>
                  </Link>
                  <Link to="/app/transfers" onClick={() => setConflictDetails(null)}>
                    <Button variant="primary" size="sm">Transfer Stock</Button>
                  </Link>
                </>
              )}
              <Button variant="ghost" size="sm" onClick={() => setConflictDetails(null)}>Close</Button>
            </div>
          </div>
        )}
      </Modal>
    </div>
  );
};
