import React, { useEffect, useState } from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { AppShell } from '../AppShell';
import { RequirePermission } from '../RequirePermission';
import { AuthContext, type AuthContextType } from '../../../context/AuthContext';
import { ThemeProvider } from '../../../context/ThemeContext';

const createMockAuth = (overrides?: Partial<AuthContextType>): AuthContextType => ({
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
    },
  ],
  currentOrg: {
    id: 'org-1',
    name: 'Acme Logistics',
    role: 'ADMIN',
  },
  permissions: new Set(['dashboard:view']),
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
  ...overrides,
});

describe('AppShell Layout & Demo Banner', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders persistent demo banner when isDemoVisitor is true', () => {
    const auth = createMockAuth({
      isDemoVisitor: true,
      user: {
        id: 'demo-user-id',
        email: 'demo.visitor@stockguard.dev',
        fullName: 'Demo Visitor',
        createdAt: new Date().toISOString(),
      },
    });

    render(
      <MemoryRouter>
        <ThemeProvider>
          <AuthContext.Provider value={auth}>
            <AppShell />
          </AuthContext.Provider>
        </ThemeProvider>
      </MemoryRouter>
    );

    const banner = screen.getByTestId('demo-visitor-banner');
    expect(banner).toBeInTheDocument();
    expect(banner).toHaveTextContent('Public Demo Mode (Read-Only)');
    expect(banner).toHaveTextContent('VIEWER ROLE');
  });

  it('does not render demo banner for normal authenticated users', () => {
    const auth = createMockAuth({
      isDemoVisitor: false,
      user: {
        id: 'user-id',
        email: 'admin@stockguard.dev',
        fullName: 'Admin User',
        createdAt: new Date().toISOString(),
      },
    });

    render(
      <MemoryRouter>
        <ThemeProvider>
          <AuthContext.Provider value={auth}>
            <AppShell />
          </AuthContext.Provider>
        </ThemeProvider>
      </MemoryRouter>
    );

    expect(screen.queryByTestId('demo-visitor-banner')).not.toBeInTheDocument();
  });

  it('hides Audit Trail from VIEWER sidebar, blocks unauthorized /app/audit-logs navigation without invoking child APIs, allows OrgSwitcher tenant switch, and remounts Outlet', async () => {
    const onProtectedFetch = vi.fn();
    const StatefulProbe: React.FC = () => {
      const [count, setCount] = useState(0);
      useEffect(() => {
        onProtectedFetch();
      }, []);
      return (
        <div>
          <span data-testid="probe-count">count:{count}</span>
          <button type="button" onClick={() => setCount((c) => c + 1)}>
            Increment Probe
          </button>
        </div>
      );
    };

    const viewerAuth = createMockAuth({
      role: 'VIEWER',
      permissions: new Set(['dashboard:view']),
      hasPermission: (p) => p === 'dashboard:view',
    });

    const { rerender } = render(
      <MemoryRouter initialEntries={['/app/audit-logs']}>
        <ThemeProvider>
          <AuthContext.Provider value={viewerAuth}>
            <Routes>
              <Route path="/app" element={<AppShell />}>
                <Route
                  path="audit-logs"
                  element={
                    <RequirePermission permission="audit:view" moduleName="Audit Trail">
                      <StatefulProbe />
                    </RequirePermission>
                  }
                />
              </Route>
            </Routes>
          </AuthContext.Provider>
        </ThemeProvider>
      </MemoryRouter>
    );

    expect(screen.queryByText('Audit Trail')).not.toBeInTheDocument();
    expect(screen.getByText('Access Restricted')).toBeInTheDocument();
    expect(screen.queryByTestId('probe-count')).not.toBeInTheDocument();
    expect(onProtectedFetch).not.toHaveBeenCalled();

    const switchOrganization = vi.fn().mockResolvedValue(undefined);
    const adminOrg1Auth = createMockAuth({
      organizations: [
        { id: 'org-1', name: 'Acme Logistics', role: 'ADMIN' },
        { id: 'org-2', name: 'Beta Corp', role: 'ADMIN' },
      ],
      currentOrg: { id: 'org-1', name: 'Acme Logistics', role: 'ADMIN' },
      permissions: new Set(['dashboard:view', 'audit:view']),
      switchOrganization,
      hasPermission: () => true,
    });

    rerender(
      <MemoryRouter initialEntries={['/app/audit-logs']}>
        <ThemeProvider>
          <AuthContext.Provider value={adminOrg1Auth}>
            <Routes>
              <Route path="/app" element={<AppShell />}>
                <Route
                  path="audit-logs"
                  element={
                    <RequirePermission permission="audit:view" moduleName="Audit Trail">
                      <StatefulProbe />
                    </RequirePermission>
                  }
                />
              </Route>
            </Routes>
          </AuthContext.Provider>
        </ThemeProvider>
      </MemoryRouter>
    );

    expect(screen.getByText('Audit Trail')).toBeInTheDocument();
    expect(onProtectedFetch).toHaveBeenCalledTimes(1);
    expect(screen.getByTestId('probe-count')).toHaveTextContent('count:0');
    fireEvent.click(screen.getByRole('button', { name: 'Increment Probe' }));
    expect(screen.getByTestId('probe-count')).toHaveTextContent('count:1');

    // Exercise OrgSwitcher dropdown selection
    fireEvent.click(screen.getByRole('button', { name: /Acme Logistics/i }));
    fireEvent.click(screen.getByRole('button', { name: /Beta Corp/i }));
    expect(switchOrganization).toHaveBeenCalledWith('org-2');

    // Switching organization must remount Outlet and clear stale page component state
    const adminOrg2Auth = createMockAuth({
      ...adminOrg1Auth,
      currentOrg: { id: 'org-2', name: 'Beta Corp', role: 'ADMIN' },
    });

    rerender(
      <MemoryRouter initialEntries={['/app/audit-logs']}>
        <ThemeProvider>
          <AuthContext.Provider value={adminOrg2Auth}>
            <Routes>
              <Route path="/app" element={<AppShell />}>
                <Route
                  path="audit-logs"
                  element={
                    <RequirePermission permission="audit:view" moduleName="Audit Trail">
                      <StatefulProbe />
                    </RequirePermission>
                  }
                />
              </Route>
            </Routes>
          </AuthContext.Provider>
        </ThemeProvider>
      </MemoryRouter>
    );

    expect(screen.getByTestId('probe-count')).toHaveTextContent('count:0');
  });
});
