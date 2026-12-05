import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { OrdersPage } from '../OrdersPage';
import * as ordersApi from '../../../api/orders';
import * as productsApi from '../../../api/products';
import * as reservationsApi from '../../../api/reservations';
import { AuthContext, type AuthContextType } from '../../../context/AuthContext';
import { ToastProvider } from '../../../context/ToastContext';
import { ApiError } from '../../../api/client';
import type { Order, OrderDetail } from '../../../types/order';
import type { Product } from '../../../types/product';
import type { Reservation } from '../../../types/reservation';

vi.mock('../../../api/orders');
vi.mock('../../../api/products');
vi.mock('../../../api/reservations');

const mockAuthContext: AuthContextType = {
  user: {
    id: 'user-1',
    email: 'admin@stockguard.dev',
    fullName: 'Test Admin',
    createdAt: new Date().toISOString(),
  },
  organizations: [
    {
      id: 'org-1',
      name: 'Acme Logistics',
      role: 'ADMIN',
      defaultCurrency: 'INR',
      timezone: 'Asia/Kolkata',
    },
  ],
  currentOrg: {
    id: 'org-1',
    name: 'Acme Logistics',
    role: 'ADMIN',
    defaultCurrency: 'INR',
    timezone: 'Asia/Kolkata',
  },
  permissions: new Set([
    'order:view',
    'order:create',
    'order:confirm',
    'order:fulfill',
    'order:cancel',
    'reservation:create',
    'reservation:release',
  ]),
  role: 'ADMIN',
  isAuthenticated: true,
  isLoading: false,
  isDemoVisitor: false,
  login: vi.fn(),
  register: vi.fn(),
  logout: vi.fn(),
  loginDemoVisitor: vi.fn(),
  switchOrganization: vi.fn(),
  updateCurrentOrgLocalization: vi.fn(),
  hasPermission: () => true,
};

const mockProducts: Product[] = [
  {
    id: 'prod-1',
    organizationId: 'org-1',
    sku: 'SKU-BULK-LIQ',
    name: 'Industrial Coolant',
    baseUom: 'L',
    allowFractional: true,
    active: true,
    createdAt: new Date().toISOString(),
    updatedAt: new Date().toISOString(),
  },
  {
    id: 'prod-2',
    organizationId: 'org-1',
    sku: 'SKU-VALVE-EA',
    name: 'Steel Valve',
    baseUom: 'EA',
    allowFractional: false,
    active: true,
    createdAt: new Date().toISOString(),
    updatedAt: new Date().toISOString(),
  },
];

describe('OrdersPage Domain Lifecycle, UOM Snapshot & Localization', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(reservationsApi.getReservationByOrderIdApi).mockRejectedValue(new Error('No reservation'));
  });

  it('renders canonical order lifecycle badges and omits retired FULFILLING filter', async () => {
    const mockOrders: Order[] = [
      {
        id: 'ord-1',
        organizationId: 'org-1',
        orderNumber: 'ORD-2026-001',
        status: 'PENDING',
        currency: 'INR',
        totalAmount: '150.00',
        createdAt: '2026-06-15T10:00:00Z',
        updatedAt: '2026-06-15T10:00:00Z',
      },
      {
        id: 'ord-2',
        organizationId: 'org-1',
        orderNumber: 'ORD-2026-002',
        status: 'CONFIRMED',
        currency: 'INR',
        totalAmount: '250.00',
        createdAt: '2026-06-15T10:00:00Z',
        updatedAt: '2026-06-15T10:00:00Z',
      },
      {
        id: 'ord-3',
        organizationId: 'org-1',
        orderNumber: 'ORD-2026-003',
        status: 'FULFILLED',
        currency: 'INR',
        totalAmount: '350.00',
        createdAt: '2026-06-15T10:00:00Z',
        updatedAt: '2026-06-15T10:00:00Z',
      },
      {
        id: 'ord-4',
        organizationId: 'org-1',
        orderNumber: 'ORD-2026-004',
        status: 'EXPIRED',
        currency: 'INR',
        totalAmount: '450.00',
        createdAt: '2026-06-15T10:00:00Z',
        updatedAt: '2026-06-15T10:00:00Z',
      },
    ];

    vi.mocked(ordersApi.listOrdersApi).mockResolvedValue(mockOrders);
    vi.mocked(productsApi.listProductsApi).mockResolvedValue(mockProducts);

    render(
      <MemoryRouter>
        <AuthContext.Provider value={mockAuthContext}>
          <ToastProvider>
            <OrdersPage />
          </ToastProvider>
        </AuthContext.Provider>
      </MemoryRouter>
    );

    await waitFor(() => {
      expect(screen.getByText('ORD-2026-001')).toBeInTheDocument();
      expect(screen.getByText('ORD-2026-004')).toBeInTheDocument();
    });

    expect(screen.getByText('PENDING')).toBeInTheDocument();
    expect(screen.getByText('CONFIRMED')).toBeInTheDocument();
    expect(screen.getByText('FULFILLED')).toBeInTheDocument();
    expect(screen.getByText('EXPIRED')).toBeInTheDocument();

    expect(screen.getByRole('option', { name: 'Expired' })).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: 'Fulfilling' })).not.toBeInTheDocument();
  });

  it('defaults new order currency from currentOrg, validates whole-number UOMs, and attaches Idempotency-Key', async () => {
    vi.mocked(ordersApi.listOrdersApi).mockResolvedValue([]);
    vi.mocked(productsApi.listProductsApi).mockResolvedValue(mockProducts);
    vi.mocked(ordersApi.createOrderApi).mockResolvedValue({
      id: 'ord-new',
      organizationId: 'org-1',
      orderNumber: 'ORD-2026-NEW',
      status: 'PENDING',
      currency: 'INR',
      totalAmount: '25.00',
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString(),
    });

    render(
      <MemoryRouter>
        <AuthContext.Provider value={mockAuthContext}>
          <ToastProvider>
            <OrdersPage />
          </ToastProvider>
        </AuthContext.Provider>
      </MemoryRouter>
    );

    await waitFor(() => {
      expect(screen.getByText('Create Order')).toBeInTheDocument();
    });

    fireEvent.click(screen.getByText('Create Order'));

    const currencyInput = screen.getByLabelText('Currency') as HTMLInputElement;
    expect(currencyInput.value).toBe('INR');

    // Switch line 1 to Steel Valve (allowFractional: false) and attempt decimal quantity
    fireEvent.change(screen.getByLabelText('Order product line 1'), { target: { value: 'prod-2' } });
    fireEvent.change(screen.getByLabelText('Order quantity line 1'), { target: { value: '2.5' } });
    fireEvent.click(screen.getByRole('button', { name: 'Submit Order' }));

    await waitFor(() => {
      expect(screen.getByText(/Fractional quantities are not permitted/i)).toBeInTheDocument();
    });
    expect(ordersApi.createOrderApi).not.toHaveBeenCalled();

    // Switch back to fractional coolant and enter valid decimal 2.500
    fireEvent.change(screen.getByLabelText('Order product line 1'), { target: { value: 'prod-1' } });
    fireEvent.change(screen.getByLabelText('Order quantity line 1'), { target: { value: '2.500' } });
    fireEvent.click(screen.getByRole('button', { name: 'Submit Order' }));

    await waitFor(() => {
      expect(ordersApi.createOrderApi).toHaveBeenCalledWith(
        {
          customerReference: undefined,
          currency: 'INR',
          items: [{ productId: 'prod-1', quantity: '2.5', unitPrice: '10' }],
        },
        expect.any(String)
      );
    });
  });

  it('preserves high-precision decimal unitPrice, computes live order total, and renders 410 expiration recovery', async () => {
    vi.mocked(ordersApi.listOrdersApi).mockResolvedValue([]);
    vi.mocked(productsApi.listProductsApi).mockResolvedValue(mockProducts);
    vi.mocked(ordersApi.createOrderApi)
      .mockRejectedValueOnce(
        new ApiError(410, 'Idempotency record expired', {
          status: 410,
          code: 'IDEMPOTENCY_RECORD_EXPIRED',
          message: 'Idempotency key expired.',
          resourceType: 'ORDER',
          resourceId: 'ord-existing-77',
        })
      )
      .mockResolvedValue({
        id: 'ord-new',
        organizationId: 'org-1',
        orderNumber: 'ORD-NEW',
        status: 'PENDING',
        currency: 'INR',
        totalAmount: '30.86',
        createdAt: '2026-06-15T10:00:00Z',
        updatedAt: '2026-06-15T10:00:00Z',
      });

    render(
      <MemoryRouter>
        <AuthContext.Provider value={mockAuthContext}>
          <ToastProvider>
            <OrdersPage />
          </ToastProvider>
        </AuthContext.Provider>
      </MemoryRouter>
    );

    await waitFor(() => {
      expect(screen.getByRole('button', { name: 'Create Order' })).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole('button', { name: 'Create Order' }));
    fireEvent.change(screen.getByLabelText('Order quantity line 1'), { target: { value: '2.5' } });
    fireEvent.change(screen.getByLabelText('Unit price line 1'), { target: { value: '12.3456' } });

    expect(screen.getByText('Estimated Total:')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Submit Order' }));

    await waitFor(() => {
      expect(screen.getByRole('alert')).toBeInTheDocument();
      expect(screen.getByText(/ID: ord-existing-77/i)).toBeInTheDocument();
      expect(screen.getByRole('link', { name: /Verify Existing Record/i })).toHaveAttribute('href', '/app/orders');
    });

    expect(ordersApi.createOrderApi).toHaveBeenCalledWith(
      expect.objectContaining({
        items: [{ productId: 'prod-1', quantity: '2.5', unitPrice: '12.3456' }],
      }),
      expect.any(String)
    );
  });

  it('displays uomSnapshot in Order Details modal and supports manual reservation release', async () => {
    const orderDetail: OrderDetail = {
      id: 'ord-active',
      organizationId: 'org-1',
      orderNumber: 'ORD-2026-099',
      customerReference: 'CUST-IND',
      status: 'PENDING',
      currency: 'INR',
      totalAmount: '250.00',
      createdAt: '2026-06-15T10:00:00Z',
      updatedAt: '2026-06-15T10:00:00Z',
      items: [
        {
          id: 'item-1',
          productId: 'prod-1',
          skuSnapshot: 'SKU-BULK-LIQ',
          nameSnapshot: 'Industrial Coolant',
          uomSnapshot: 'L',
          quantity: '12.5000',
          unitPrice: 20,
        },
      ],
    };
    const activeReservation: Reservation = {
      id: 'res-active',
      organizationId: 'org-1',
      orderId: 'ord-active',
      status: 'ACTIVE',
      expiresAt: '2026-06-15T10:15:00Z',
      allocations: [],
      createdAt: '2026-06-15T10:00:00Z',
      updatedAt: '2026-06-15T10:00:00Z',
    };

    vi.mocked(ordersApi.listOrdersApi).mockResolvedValue([orderDetail]);
    vi.mocked(productsApi.listProductsApi).mockResolvedValue(mockProducts);
    vi.mocked(ordersApi.getOrderApi).mockResolvedValue(orderDetail);
    vi.mocked(reservationsApi.getReservationByOrderIdApi).mockResolvedValue(activeReservation);
    vi.mocked(reservationsApi.releaseOrderReservationApi).mockResolvedValue({
      ...activeReservation,
      status: 'RELEASED',
    });

    render(
      <MemoryRouter>
        <AuthContext.Provider value={mockAuthContext}>
          <ToastProvider>
            <OrdersPage />
          </ToastProvider>
        </AuthContext.Provider>
      </MemoryRouter>
    );

    await waitFor(() => {
      expect(screen.getByText('ORD-2026-099')).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTitle('Inspect Items'));

    await waitFor(() => {
      expect(screen.getByText('12.5 L')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Release Reservation' })).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole('button', { name: 'Release Reservation' }));

    await waitFor(() => {
      expect(reservationsApi.releaseOrderReservationApi).toHaveBeenCalledWith('ord-active', expect.any(String));
    });
  });
});
