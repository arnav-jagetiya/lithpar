import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { ReconciliationPage } from '../ReconciliationPage';
import * as reconciliationApi from '../../../api/reconciliation';
import * as productsApi from '../../../api/products';
import * as warehousesApi from '../../../api/warehouses';
import * as orgsApi from '../../../api/organizations';
import { AuthContext, type AuthContextType } from '../../../context/AuthContext';
import { ToastProvider } from '../../../context/ToastContext';
import { ApiError } from '../../../api/client';
import type { Discrepancy } from '../../../types/discrepancy';
import type { Product } from '../../../types/product';
import type { Warehouse } from '../../../types/warehouse';

vi.mock('../../../api/reconciliation');
vi.mock('../../../api/products');
vi.mock('../../../api/warehouses');
vi.mock('../../../api/organizations');

const mockAuthContext: AuthContextType = {
  user: {
    id: 'user-1',
    email: 'admin@stockguard.dev',
    fullName: 'Test Admin',
    createdAt: new Date().toISOString(),
  },
  organizations: [{ id: 'org-1', name: 'Acme Logistics', role: 'ADMIN', defaultCurrency: 'USD', timezone: 'UTC' }],
  currentOrg: { id: 'org-1', name: 'Acme Logistics', role: 'ADMIN', defaultCurrency: 'USD', timezone: 'UTC' },
  permissions: new Set(['inventory:view', 'inventory:reconcile']),
  role: 'ADMIN',
  isAuthenticated: true,
  isLoading: false,
  isDemoVisitor: false,
  login: vi.fn(),
  register: vi.fn(),
  logout: vi.fn(),
  loginDemoVisitor: vi.fn(),
  switchOrganization: vi.fn(),
  hasPermission: () => true,
};

const mockProducts: Product[] = [
  {
    id: 'prod-1',
    organizationId: 'org-1',
    sku: 'SKU-CHEM-01',
    name: 'Catalyst Solution',
    baseUom: 'L',
    allowFractional: true,
    active: true,
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
  },
];

const mockWarehouses: Warehouse[] = [
  {
    id: 'wh-1',
    organizationId: 'org-1',
    code: 'WH-EAST',
    name: 'East Plant',
    priority: 1,
    active: true,
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
  },
];

const mockDiscrepancy: Discrepancy = {
  id: 'disc-1',
  organizationId: 'org-1',
  productId: 'prod-1',
  warehouseId: 'wh-1',
  discrepancyType: 'DELTA_MISMATCH',
  observedBalanceOnHand: '100.1250',
  observedLedgerOnHand: '100.3750',
  observedBalanceReserved: '10.0000',
  observedLedgerReserved: '10.0000',
  consecutiveDetectionCount: 2,
  firstDetectedAt: '2026-06-14T10:00:00Z',
  lastDetectedAt: '2026-06-15T10:00:00Z',
  status: 'OPEN',
  version: 3,
};

describe('ReconciliationPage Sweep Idempotency, BigInt Math & Triage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(reconciliationApi.listDiscrepanciesApi).mockResolvedValue({
      items: [mockDiscrepancy],
      totalCount: 1,
      limit: 20,
      offset: 0,
    });
    vi.mocked(productsApi.listProductsApi).mockResolvedValue(mockProducts);
    vi.mocked(warehousesApi.listWarehousesApi).mockResolvedValue(mockWarehouses);
    vi.mocked(orgsApi.getMembershipsApi).mockResolvedValue([]);
  });

  it('triggers reconciliation sweep with Idempotency-Key, renders discrepancy breakdown, and handles 410 recovery', async () => {
    vi.mocked(reconciliationApi.triggerReconciliationApi)
      .mockResolvedValueOnce({
        organizationId: 'org-1',
        totalBalancesInspected: 10,
        matchingBalances: 9,
        discrepantBalances: 1,
        discrepancies: [
          {
            productId: 'prod-1',
            warehouseId: 'wh-1',
            balanceOnHand: '100.1250',
            ledgerOnHandSum: '100.3750',
            balanceReserved: '10.0000',
            ledgerReservedSum: '10.0000',
            discrepancyType: 'DELTA_MISMATCH',
          },
        ],
        reconciledAt: '2026-06-15T11:00:00Z',
      })
      .mockRejectedValueOnce(
        new ApiError(410, 'Idempotency key expired', {
          status: 410,
          code: 'IDEMPOTENCY_RECORD_EXPIRED',
          message: 'Sweep key expired.',
          resourceType: 'RECONCILIATION',
          resourceId: 'sweep-old-1',
        })
      );

    render(
      <AuthContext.Provider value={mockAuthContext}>
        <ToastProvider>
          <ReconciliationPage />
        </ToastProvider>
      </AuthContext.Provider>
    );

    await waitFor(() => {
      expect(screen.getByText('SKU-CHEM-01 — Catalyst Solution')).toBeInTheDocument();
      expect(screen.getByText('(-0.25)')).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId('trigger-sweep-btn'));
    fireEvent.click(screen.getByRole('button', { name: 'Execute Sweep' }));

    await waitFor(() => {
      expect(reconciliationApi.triggerReconciliationApi).toHaveBeenCalledWith(expect.any(String));
      expect(screen.getByText('Reconciliation Sweep Complete')).toBeInTheDocument();
      expect(screen.getByText(/OnHand 100.125 vs Ledger 100.375/i)).toBeInTheDocument();
    });

    // Second sweep simulates 410 expiration banner
    fireEvent.click(screen.getByTestId('trigger-sweep-btn'));
    fireEvent.click(screen.getByRole('button', { name: 'Execute Sweep' }));

    await waitFor(() => {
      expect(screen.getAllByText(/Previous submission expired from 7-day replay cache/i).length).toBeGreaterThanOrEqual(1);
      expect(screen.getByText(/ID: sweep-old-1/i)).toBeInTheDocument();
      expect(screen.getByText(/Verify Existing Record/i)).toHaveAttribute('href', '/app/reconciliation');
    });
  });

  it('requires mandatory resolution reason on RESOLVED triage and submits version for optimistic locking', async () => {
    vi.mocked(reconciliationApi.updateDiscrepancyApi).mockResolvedValue({
      ...mockDiscrepancy,
      status: 'RESOLVED',
      version: 4,
    });

    render(
      <AuthContext.Provider value={mockAuthContext}>
        <ToastProvider>
          <ReconciliationPage />
        </ToastProvider>
      </AuthContext.Provider>
    );

    await waitFor(() => {
      expect(screen.getByText('SKU-CHEM-01 — Catalyst Solution')).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole('button', { name: 'Triage' }));
    fireEvent.change(screen.getByLabelText('Transition Lifecycle Status'), { target: { value: 'RESOLVED' } });
    fireEvent.submit(screen.getByRole('dialog').querySelector('form')!);

    expect(screen.getByText(/Resolution reason is mandatory/i)).toBeInTheDocument();
    expect(reconciliationApi.updateDiscrepancyApi).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText(/Mandatory Resolution \/ Rejection Reason/i), {
      target: { value: 'Cycle count adjustment verified' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save Triage Decision' }));

    await waitFor(() => {
      expect(reconciliationApi.updateDiscrepancyApi).toHaveBeenCalledWith('disc-1', {
        version: 3,
        status: 'RESOLVED',
        assignedToUserId: null,
        investigationNotes: undefined,
        resolutionReason: 'Cycle count adjustment verified',
      });
    });
  });

  it('displays optimistic-lock conflict error and keeps triage modal open when updateDiscrepancyApi returns 409', async () => {
    vi.mocked(reconciliationApi.updateDiscrepancyApi).mockRejectedValueOnce(
      new ApiError(409, 'Version mismatch: discrepancy was modified concurrently by another operator.', {
        status: 409,
        code: 'OPTIMISTIC_LOCK_CONFLICT',
        message: 'Version mismatch: discrepancy was modified concurrently by another operator.',
      })
    );

    render(
      <AuthContext.Provider value={mockAuthContext}>
        <ToastProvider>
          <ReconciliationPage />
        </ToastProvider>
      </AuthContext.Provider>
    );

    await waitFor(() => {
      expect(screen.getByText('SKU-CHEM-01 — Catalyst Solution')).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole('button', { name: 'Triage' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save Triage Decision' }));

    await waitFor(() => {
      expect(screen.getByRole('dialog')).toBeInTheDocument();
      expect(screen.getByText(/Version mismatch: discrepancy was modified concurrently/i)).toBeInTheDocument();
    });
  });
});
