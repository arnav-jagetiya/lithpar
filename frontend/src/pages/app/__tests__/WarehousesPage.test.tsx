import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { WarehousesPage } from '../WarehousesPage';
import * as warehousesApi from '../../../api/warehouses';
import { ApiError } from '../../../api/client';
import { AuthContext, type AuthContextType } from '../../../context/AuthContext';
import { ToastProvider } from '../../../context/ToastContext';
import type { Warehouse } from '../../../types/warehouse';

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
  permissions: new Set(['warehouse:view', 'warehouse:manage']),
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

const mockWarehouses: Warehouse[] = [
  {
    id: 'wh-1',
    organizationId: 'org-1',
    code: 'WH-MUM',
    name: 'Mumbai Hub',
    location: 'Navi Mumbai Sector 4',
    priority: 1,
    active: true,
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
  },
  {
    id: 'wh-2',
    organizationId: 'org-1',
    code: 'WH-OLD',
    name: 'Legacy Annex',
    location: 'Pune Annex',
    priority: 5,
    active: false,
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
  },
];

describe('WarehousesPage Lifecycle, Activation & 409 Conflict Recovery', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(warehousesApi.listWarehousesApi).mockResolvedValue(mockWarehouses);
  });

  it('displays facility location, activates inactive warehouses, and renders 409 conflict details', async () => {
    vi.mocked(warehousesApi.activateWarehouseApi).mockResolvedValue({ ...mockWarehouses[1], active: true });
    vi.mocked(warehousesApi.deactivateWarehouseApi).mockRejectedValueOnce(
      new ApiError(409, 'Cannot deactivate warehouse with active on-hand or reserved stock.', {
        status: 409,
        code: 'WAREHOUSE_HAS_ACTIVE_STOCK',
        message: 'Cannot deactivate warehouse with active on-hand or reserved stock.',
        details: { warehouseId: 'wh-1', affectedSkuCount: 3, totalOnHand: '150', totalReserved: '12.5' },
      })
    );

    render(
      <AuthContext.Provider value={mockAuthContext}>
        <ToastProvider>
          <WarehousesPage />
        </ToastProvider>
      </AuthContext.Provider>
    );

    await waitFor(() => {
      expect(screen.getByText('Navi Mumbai Sector 4')).toBeInTheDocument();
      expect(screen.getByText('Pune Annex')).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTitle('Activate Facility'));
    await waitFor(() => {
      expect(warehousesApi.activateWarehouseApi).toHaveBeenCalledWith('wh-2');
    });

    fireEvent.click(screen.getByTitle('Deactivate Facility'));
    fireEvent.click(screen.getByRole('button', { name: 'Deactivate' }));

    await waitFor(() => {
      expect(screen.getByText('Cannot Deactivate Warehouse')).toBeInTheDocument();
      expect(screen.getByText(/SKUs: 3/i)).toBeInTheDocument();
      expect(screen.getByText(/Reserved: 12.5/i)).toBeInTheDocument();
    });
  });
});
