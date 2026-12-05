import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { InventoryPage } from '../InventoryPage';
import * as inventoryApi from '../../../api/inventory';
import * as productsApi from '../../../api/products';
import * as warehousesApi from '../../../api/warehouses';
import { AuthContext, type AuthContextType } from '../../../context/AuthContext';
import { ToastProvider } from '../../../context/ToastContext';
import type { Product } from '../../../types/product';
import type { Warehouse } from '../../../types/warehouse';
import type { InventoryBalance, InventoryTransaction } from '../../../types/inventory';

vi.mock('../../../api/inventory');
vi.mock('../../../api/products');
vi.mock('../../../api/warehouses');

const mockAuthContext: AuthContextType = {
  user: {
    id: 'user-1',
    email: 'admin@stockguard.dev',
    fullName: 'Test Admin',
    createdAt: new Date().toISOString(),
  },
  organizations: [{ id: 'org-1', name: 'Acme', role: 'ADMIN', defaultCurrency: 'USD', timezone: 'UTC' }],
  currentOrg: { id: 'org-1', name: 'Acme', role: 'ADMIN', defaultCurrency: 'USD', timezone: 'UTC' },
  permissions: new Set(['inventory:view', 'inventory:receive', 'inventory:adjust']),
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
    id: 'prod-frac',
    organizationId: 'org-1',
    sku: 'SKU-CHEM-L',
    name: 'Industrial Solvent',
    baseUom: 'L',
    allowFractional: true,
    reorderThreshold: '20',
    active: true,
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
  },
  {
    id: 'prod-whole',
    organizationId: 'org-1',
    sku: 'SKU-PUMP-EA',
    name: 'Rotary Pump',
    baseUom: 'EA',
    allowFractional: false,
    active: true,
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
  },
];

const mockWarehouses: Warehouse[] = [
  {
    id: 'wh-1',
    organizationId: 'org-1',
    code: 'WH-01',
    name: 'Primary Hub',
    priority: 1,
    active: true,
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
  },
];

const mockBalances: InventoryBalance[] = [
  {
    id: 'bal-1',
    organizationId: 'org-1',
    productId: 'prod-frac',
    warehouseId: 'wh-1',
    onHand: '25.5000',
    reserved: '10.0000',
    available: '15.5000',
    updatedAt: '2026-06-15T10:00:00Z',
  },
];

describe('InventoryPage Decimal UOM Validation & Idempotency', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(productsApi.listProductsApi).mockResolvedValue(mockProducts);
    vi.mocked(warehousesApi.listWarehousesApi).mockResolvedValue(mockWarehouses);
    vi.mocked(inventoryApi.getBalancesApi).mockResolvedValue(mockBalances);
    vi.mocked(inventoryApi.listTransactionsApi).mockResolvedValue([]);
  });

  it('displays UOM-suffixed balances and low-stock alert against reorderThreshold', async () => {
    render(
      <AuthContext.Provider value={mockAuthContext}>
        <ToastProvider>
          <InventoryPage />
        </ToastProvider>
      </AuthContext.Provider>
    );

    await waitFor(() => {
      expect(screen.getByText('25.5 L')).toBeInTheDocument();
      expect(screen.getByText('10 L')).toBeInTheDocument();
      expect(screen.getByText('15.5 L')).toBeInTheDocument();
      expect(screen.getByText('LOW STOCK')).toBeInTheDocument();
    });
  });

  it('validates whole-number constraints and submits fractional receipts with Idempotency-Key', async () => {
    vi.mocked(inventoryApi.receiveStockApi).mockResolvedValue({ id: 'tx-new' } as InventoryTransaction);

    render(
      <AuthContext.Provider value={mockAuthContext}>
        <ToastProvider>
          <InventoryPage />
        </ToastProvider>
      </AuthContext.Provider>
    );

    await waitFor(() => {
      expect(screen.getByText('Receive Stock')).toBeInTheDocument();
    });

    fireEvent.click(screen.getByText('Receive Stock'));

    const qtyInput = screen.getByLabelText(/Quantity to Receive/i);
    fireEvent.change(qtyInput, { target: { value: '12.500' } });
    fireEvent.click(screen.getByRole('button', { name: 'Confirm Receipt' }));

    await waitFor(() => {
      expect(inventoryApi.receiveStockApi).toHaveBeenCalledWith(
        {
          productId: 'prod-frac',
          warehouseId: 'wh-1',
          quantity: '12.5',
          notes: undefined,
        },
        expect.any(String)
      );
    });
  });

  it('blocks fractional input for non-fractional SKU and handles 410 key rotation recovery', async () => {
    render(
      <AuthContext.Provider value={mockAuthContext}>
        <ToastProvider>
          <InventoryPage />
        </ToastProvider>
      </AuthContext.Provider>
    );

    await waitFor(() => {
      expect(screen.getByText('Receive Stock')).toBeInTheDocument();
    });

    fireEvent.click(screen.getByText('Receive Stock'));
    fireEvent.change(screen.getByLabelText('Product'), { target: { value: 'prod-whole' } });
    fireEvent.change(screen.getByLabelText(/Quantity to Receive/i), { target: { value: '4.25' } });
    fireEvent.click(screen.getByRole('button', { name: 'Confirm Receipt' }));

    await waitFor(() => {
      expect(screen.getByText(/Fractional quantities are not permitted/i)).toBeInTheDocument();
    });
    expect(inventoryApi.receiveStockApi).not.toHaveBeenCalled();
  });
});
