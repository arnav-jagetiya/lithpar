import { lazy, Suspense } from 'react';
import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom';
import { ThemeProvider } from './context/ThemeContext';
import { AuthProvider } from './context/AuthContext';
import { ToastProvider } from './context/ToastContext';
import { LoadingSpinner } from './components/common/LoadingSpinner';

// Route-level Code Splitting
const MarketingPage = lazy(() => import('./pages/marketing/MarketingPage').then((m) => ({ default: m.MarketingPage })));
const LoginPage = lazy(() => import('./pages/auth/LoginPage').then((m) => ({ default: m.LoginPage })));
const RegisterPage = lazy(() => import('./pages/auth/RegisterPage').then((m) => ({ default: m.RegisterPage })));
import { AppShell } from './components/layout/AppShell';
import { RequirePermission } from './components/layout/RequirePermission';

// Authenticated Application Modules
const DashboardPage = lazy(() => import('./pages/app/DashboardPage').then((m) => ({ default: m.DashboardPage })));
const ProductsPage = lazy(() => import('./pages/app/ProductsPage').then((m) => ({ default: m.ProductsPage })));
const WarehousesPage = lazy(() => import('./pages/app/WarehousesPage').then((m) => ({ default: m.WarehousesPage })));
const InventoryPage = lazy(() => import('./pages/app/InventoryPage').then((m) => ({ default: m.InventoryPage })));
const OrdersPage = lazy(() => import('./pages/app/OrdersPage').then((m) => ({ default: m.OrdersPage })));
const ReservationsPage = lazy(() => import('./pages/app/ReservationsPage').then((m) => ({ default: m.ReservationsPage })));
const TransfersPage = lazy(() => import('./pages/app/TransfersPage').then((m) => ({ default: m.TransfersPage })));
const ReconciliationPage = lazy(() => import('./pages/app/ReconciliationPage').then((m) => ({ default: m.ReconciliationPage })));
const AuditLogsPage = lazy(() => import('./pages/app/AuditLogsPage').then((m) => ({ default: m.AuditLogsPage })));
const TeamPage = lazy(() => import('./pages/app/TeamPage').then((m) => ({ default: m.TeamPage })));

const RouteLoadingFallback = () => (
  <div className="min-h-screen bg-[#F4F5EF] dark:bg-[#0B100F] flex items-center justify-center">
    <LoadingSpinner size="lg" message="Loading StockGuard module..." />
  </div>
);

export default function App() {
  return (
    <BrowserRouter>
      <ThemeProvider>
        <AuthProvider>
          <ToastProvider>
            <Suspense fallback={<RouteLoadingFallback />}>
              <Routes>
                {/* Public Marketing Page */}
                <Route path="/" element={<MarketingPage />} />

                {/* Authentication Screens */}
                <Route path="/login" element={<LoginPage />} />
                <Route path="/register" element={<RegisterPage />} />

                {/* Authenticated Operations Console */}
                <Route path="/app" element={<AppShell />}>
                  <Route index element={<Navigate to="/app/dashboard" replace />} />
                  <Route path="dashboard" element={<RequirePermission permission="dashboard:view" moduleName="Operations Overview"><DashboardPage /></RequirePermission>} />
                  <Route path="products" element={<RequirePermission permission="product:view" moduleName="Product Catalog"><ProductsPage /></RequirePermission>} />
                  <Route path="warehouses" element={<RequirePermission permission="warehouse:view" moduleName="Warehouse Facilities"><WarehousesPage /></RequirePermission>} />
                  <Route path="inventory" element={<RequirePermission permission="inventory:view" moduleName="Inventory & Ledger"><InventoryPage /></RequirePermission>} />
                  <Route path="orders" element={<RequirePermission permission="order:view" moduleName="Order Pipeline"><OrdersPage /></RequirePermission>} />
                  <Route path="reservations" element={<RequirePermission permission="reservation:view" moduleName="Stock Reservations"><ReservationsPage /></RequirePermission>} />
                  <Route path="transfers" element={<RequirePermission permission="transfer:view" moduleName="Facility Transfers"><TransfersPage /></RequirePermission>} />
                  <Route path="reconciliation" element={<RequirePermission permission="inventory:discrepancy:view" moduleName="Inventory Reconciliation"><ReconciliationPage /></RequirePermission>} />
                  <Route path="audit-logs" element={<RequirePermission permission="audit:view" moduleName="Immutable Audit Trail"><AuditLogsPage /></RequirePermission>} />
                  <Route path="team" element={<RequirePermission permission="membership:view" moduleName="Team & Localization Settings"><TeamPage /></RequirePermission>} />
                </Route>

                {/* Wildcard / Catch-All */}
                <Route path="*" element={<Navigate to="/" replace />} />
              </Routes>
            </Suspense>
          </ToastProvider>
        </AuthProvider>
      </ThemeProvider>
    </BrowserRouter>
  );
}
