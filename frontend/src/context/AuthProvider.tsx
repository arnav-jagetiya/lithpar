import React, { useEffect, useState, useCallback, useMemo } from 'react';
import type { OrganizationSummary, RegisterRequest, Role, UserSummary } from '../types/auth';
import {
  loginApi,
  registerApi,
  logoutApi,
  refreshApi,
  switchOrgApi,
  demoLoginApi,
} from '../api/auth';
import {
  setAuthToken,
  setActiveOrganizationId,
  setOnUnauthorized,
} from '../api/client';
import { AuthContext } from './AuthContext';

const ACTIVE_ORG_STORAGE_KEY = 'stockguard_active_org_id';
let inFlightRefreshPromise: Promise<boolean> | null = null;

export const AuthProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [user, setUser] = useState<UserSummary | null>(null);
  const [organizations, setOrganizations] = useState<OrganizationSummary[]>([]);
  const [currentOrg, setCurrentOrg] = useState<OrganizationSummary | null>(null);
  const [permissions, setPermissions] = useState<Set<string>>(new Set());
  const [isLoading, setIsLoading] = useState(true);

  const applyOrganization = useCallback(async (org: OrganizationSummary) => {
    setCurrentOrg(org);
    setActiveOrganizationId(org.id);
    localStorage.setItem(ACTIVE_ORG_STORAGE_KEY, org.id);

    try {
      const switchRes = await switchOrgApi(org.id);
      setPermissions(new Set(switchRes.permissions));
      if (switchRes.defaultCurrency || switchRes.timezone) {
        setCurrentOrg((prev) =>
          prev && prev.id === org.id
            ? {
                ...prev,
                defaultCurrency: switchRes.defaultCurrency ?? prev.defaultCurrency,
                timezone: switchRes.timezone ?? prev.timezone,
              }
            : prev
        );
      }
    } catch {
      // Fallback permissions based on role if switch-org call encounters transient issue
      setPermissions(getDefaultPermissionsForRole(org.role));
    }
  }, []);

  const handleSilentRefresh = useCallback(async (): Promise<boolean> => {
    if (inFlightRefreshPromise) {
      return inFlightRefreshPromise;
    }

    inFlightRefreshPromise = (async () => {
      try {
        const res = await refreshApi();
        const orgs = res.availableOrganizations || res.organizations || [];
        setAuthToken(res.accessToken);
        setUser(res.user);
        setOrganizations(orgs);

        const savedOrgId = localStorage.getItem(ACTIVE_ORG_STORAGE_KEY);
        const targetOrg = orgs.find((o) => o.id === savedOrgId) || orgs[0];

        if (targetOrg) {
          await applyOrganization(targetOrg);
        }
        return true;
      } catch {
        setAuthToken(null);
        setUser(null);
        setOrganizations([]);
        setCurrentOrg(null);
        setPermissions(new Set());
        setActiveOrganizationId(null);
        return false;
      } finally {
        inFlightRefreshPromise = null;
      }
    })();

    return inFlightRefreshPromise;
  }, [applyOrganization]);

  useEffect(() => {
    // Register global 401 recovery handler in API client
    setOnUnauthorized(handleSilentRefresh);

    // Initial session restoration attempt from cookie
    const initSession = async () => {
      try {
        await handleSilentRefresh();
      } finally {
        setIsLoading(false);
      }
    };
    initSession();
  }, [handleSilentRefresh]);

  const login = useCallback(async (email: string, pass: string) => {
    setIsLoading(true);
    try {
      const res = await loginApi(email, pass);
      const orgs = res.availableOrganizations || res.organizations || [];
      setAuthToken(res.accessToken);
      setUser(res.user);
      setOrganizations(orgs);

      const savedOrgId = localStorage.getItem(ACTIVE_ORG_STORAGE_KEY);
      const targetOrg = orgs.find((o) => o.id === savedOrgId) || orgs[0];

      if (targetOrg) {
        await applyOrganization(targetOrg);
      }
    } finally {
      setIsLoading(false);
    }
  }, [applyOrganization]);

  const register = useCallback(async (data: RegisterRequest) => {
    setIsLoading(true);
    try {
      const res = await registerApi(data);
      const orgs = res.availableOrganizations || res.organizations || [];
      setAuthToken(res.accessToken);
      setUser(res.user);
      setOrganizations(orgs);

      const targetOrg = orgs[0];
      if (targetOrg) {
        await applyOrganization(targetOrg);
      }
    } finally {
      setIsLoading(false);
    }
  }, [applyOrganization]);

  const logout = useCallback(async () => {
    try {
      await logoutApi();
    } catch {
      // Best-effort logout
    } finally {
      setAuthToken(null);
      setUser(null);
      setOrganizations([]);
      setCurrentOrg(null);
      setPermissions(new Set());
      setActiveOrganizationId(null);
      localStorage.removeItem(ACTIVE_ORG_STORAGE_KEY);
    }
  }, []);

  const loginDemoVisitor = useCallback(async (signal?: AbortSignal) => {
    setIsLoading(true);
    try {
      const res = await demoLoginApi(signal);
      const orgs = res.availableOrganizations || res.organizations || [];
      setAuthToken(res.accessToken);
      setUser(res.user);
      setOrganizations(orgs);

      const savedOrgId = localStorage.getItem(ACTIVE_ORG_STORAGE_KEY);
      const acmeOrg =
        orgs.find((o) => o.name.toLowerCase().includes('acme')) ||
        orgs.find((o) => o.id === savedOrgId) ||
        orgs[0];

      if (acmeOrg) {
        await applyOrganization(acmeOrg);
      }
    } finally {
      setIsLoading(false);
    }
  }, [applyOrganization]);

  const switchOrganization = useCallback(async (orgId: string) => {
    const org = organizations.find((o) => o.id === orgId);
    if (!org) return;
    await applyOrganization(org);
  }, [organizations, applyOrganization]);

  const updateCurrentOrgLocalization = useCallback((defaultCurrency: string, timezone: string) => {
    setCurrentOrg((prev) => (prev ? { ...prev, defaultCurrency, timezone } : prev));
    setOrganizations((prev) =>
      prev.map((o) =>
        currentOrg && o.id === currentOrg.id ? { ...o, defaultCurrency, timezone } : o
      )
    );
  }, [currentOrg]);

  const hasPermission = useCallback((permission: string): boolean => {
    if (!currentOrg) return false;
    if (currentOrg.role === 'ADMIN') return true;
    return permissions.has(permission);
  }, [currentOrg, permissions]);

  const isDemoVisitor = user?.email === 'demo.visitor@stockguard.dev';

  const contextValue = useMemo(
    () => ({
      user,
      organizations,
      currentOrg,
      permissions,
      role: currentOrg ? currentOrg.role : null,
      isAuthenticated: !!user && !!currentOrg,
      isLoading,
      isDemoVisitor,
      login,
      register,
      logout,
      loginDemoVisitor,
      switchOrganization,
      updateCurrentOrgLocalization,
      hasPermission,
    }),
    [
      user,
      organizations,
      currentOrg,
      permissions,
      isLoading,
      isDemoVisitor,
      login,
      register,
      logout,
      loginDemoVisitor,
      switchOrganization,
      updateCurrentOrgLocalization,
      hasPermission,
    ]
  );

  return (
    <AuthContext.Provider value={contextValue}>
      {children}
    </AuthContext.Provider>
  );
};

function getDefaultPermissionsForRole(role: Role): Set<string> {
  const all = [
    'dashboard:view',
    'reports:view',
    'inventory:view',
    'inventory:receive',
    'inventory:adjust',
    'inventory:discrepancy:view',
    'inventory:reconcile',
    'product:view',
    'product:manage',
    'warehouse:view',
    'warehouse:manage',
    'transfer:view',
    'transfer:execute',
    'order:view',
    'order:create',
    'order:confirm',
    'order:fulfill',
    'order:cancel',
    'reservation:view',
    'reservation:create',
    'reservation:release',
    'membership:view',
    'membership:manage',
    'audit:view',
  ];

  if (role === 'ADMIN') return new Set(all);
  if (role === 'MANAGER') {
    return new Set(all.filter((p) => p !== 'membership:manage'));
  }
  if (role === 'OPERATOR') {
    return new Set([
      'dashboard:view',
      'reports:view',
      'inventory:view',
      'inventory:receive',
      'inventory:adjust',
      'product:view',
      'warehouse:view',
      'transfer:view',
      'transfer:execute',
      'order:view',
      'order:create',
      'order:confirm',
      'order:fulfill',
      'order:cancel',
      'reservation:view',
      'reservation:create',
      'reservation:release',
      'membership:view',
    ]);
  }
  return new Set([
    'dashboard:view',
    'reports:view',
    'inventory:view',
    'inventory:discrepancy:view',
    'product:view',
    'warehouse:view',
    'transfer:view',
    'order:view',
    'reservation:view',
    'membership:view',
  ]);
}
