import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { ReservationsPage } from '../ReservationsPage';
import * as reservationsApi from '../../../api/reservations';
import * as ordersApi from '../../../api/orders';
import { AuthContext, type AuthContextType } from '../../../context/AuthContext';
import { ToastProvider } from '../../../context/ToastContext';
import type { Reservation } from '../../../types/reservation';

vi.mock('../../../api/reservations');
vi.mock('../../../api/orders');

const mockAuthContext: AuthContextType = {
  user: {
    id: 'user-1',
    email: 'admin@stockguard.dev',
    fullName: 'Test Admin',
    createdAt: new Date().toISOString(),
  },
  organizations: [
    { id: 'org-1', name: 'Acme Logistics', role: 'ADMIN', defaultCurrency: 'INR', timezone: 'Asia/Kolkata' },
  ],
  currentOrg: {
    id: 'org-1',
    name: 'Acme Logistics',
    role: 'ADMIN',
    defaultCurrency: 'INR',
    timezone: 'Asia/Kolkata',
  },
  permissions: new Set(['reservation:view', 'reservation:create', 'reservation:release']),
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

const ORDER_UUID = '11111111-1111-4111-8111-111111111111';
const RES_UUID = '22222222-2222-4222-8222-222222222222';

describe('ReservationsPage Release, Re-Reserve & Nullable ExpiresAt', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(ordersApi.listOrdersApi).mockResolvedValue([]);
  });

  it('displays Cleared (Confirmed) when expiresAt is null on CONSUMED reservations', async () => {
    const consumedRes: Reservation = {
      id: RES_UUID,
      organizationId: 'org-1',
      orderId: ORDER_UUID,
      status: 'CONSUMED',
      expiresAt: null,
      allocations: [
        {
          id: 'alloc-1',
          orderItemId: 'oi-1',
          productId: 'prod-1',
          warehouseId: 'wh-1',
          quantity: '15.2500',
          createdAt: '2026-06-15T10:00:00Z',
        },
      ],
      createdAt: '2026-06-15T10:00:00Z',
      updatedAt: '2026-06-15T10:05:00Z',
    };
    vi.mocked(reservationsApi.getReservationByOrderIdApi).mockResolvedValue(consumedRes);

    render(
      <AuthContext.Provider value={mockAuthContext}>
        <ToastProvider>
          <ReservationsPage />
        </ToastProvider>
      </AuthContext.Provider>
    );

    fireEvent.change(screen.getByPlaceholderText(/550e8400/i), { target: { value: ORDER_UUID } });
    fireEvent.click(screen.getByRole('button', { name: /Lookup Allocation/i }));

    await waitFor(() => {
      expect(screen.getByText('Cleared (Confirmed)')).toBeInTheDocument();
      expect(screen.getByText('15.25')).toBeInTheDocument();
    });
  });

  it('releases an ACTIVE reservation and enables Re-Reserve Stock', async () => {
    const activeRes: Reservation = {
      id: RES_UUID,
      organizationId: 'org-1',
      orderId: ORDER_UUID,
      status: 'ACTIVE',
      expiresAt: '2026-06-15T10:15:00Z',
      allocations: [],
      createdAt: '2026-06-15T10:00:00Z',
      updatedAt: '2026-06-15T10:00:00Z',
    };
    const releasedRes: Reservation = { ...activeRes, status: 'RELEASED' };
    vi.mocked(reservationsApi.getReservationByOrderIdApi).mockResolvedValue(activeRes);
    vi.mocked(reservationsApi.releaseReservationApi).mockResolvedValue(releasedRes);
    vi.mocked(reservationsApi.reserveOrderApi).mockResolvedValue(activeRes);

    render(
      <AuthContext.Provider value={mockAuthContext}>
        <ToastProvider>
          <ReservationsPage />
        </ToastProvider>
      </AuthContext.Provider>
    );

    fireEvent.change(screen.getByPlaceholderText(/550e8400/i), { target: { value: ORDER_UUID } });
    fireEvent.click(screen.getByRole('button', { name: /Lookup Allocation/i }));

    await waitFor(() => {
      expect(screen.getByRole('button', { name: 'Release Reservation' })).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole('button', { name: 'Release Reservation' }));
    const releaseButtons = screen.getAllByRole('button', { name: 'Release Reservation' });
    fireEvent.click(releaseButtons[releaseButtons.length - 1]);

    await waitFor(() => {
      expect(reservationsApi.releaseReservationApi).toHaveBeenCalledWith(RES_UUID, expect.any(String));
      expect(screen.getByRole('button', { name: 'Re-Reserve Stock' })).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole('button', { name: 'Re-Reserve Stock' }));
    await waitFor(() => {
      expect(reservationsApi.reserveOrderApi).toHaveBeenCalledWith(ORDER_UUID, expect.any(String));
    });
  });
});
