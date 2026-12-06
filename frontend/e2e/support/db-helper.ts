import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';
import {
  assertAllowedPgContainer,
  resolvePgContainer,
  type E2ERunState,
} from './env.ts';

const UUID_REGEX = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function assertUuid(val: string, label: string): string {
  if (!UUID_REGEX.test(val)) {
    throw new Error(`Invalid UUID for ${label}: ${val}`);
  }
  return val;
}

function sqlLiteral(val: string): string {
  return `'${val.replace(/'/g, "''")}'`;
}

export function runPsql(pgContainer: string, sql: string): string {
  const safeContainer = assertAllowedPgContainer(pgContainer);
  return execFileSync(
    'docker',
    ['exec', '-i', safeContainer, 'psql', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', 'stockguard', '-t', '-A', '-F', '|'],
    { input: sql, encoding: 'utf8' },
  ).trim();
}

export function generateEphemeralPassword(): string {
  return `SgE2e!${crypto.randomBytes(15).toString('base64url')}9`;
}

export function provisionRunFixtures(params: {
  runId: string;
  baseUrl: string;
  adminEmail: string;
  adminPassword: string;
  primaryOrgName: string;
}): E2ERunState {
  const pgContainer = resolvePgContainer();

  // Verify database readiness & lookup bootstrapped admin + primary organization
  const lookupSql = `
    SELECT u.id, o.id, o.name, o.default_currency, o.timezone
    FROM users u
    JOIN organization_memberships om ON om.user_id = u.id AND om.active = TRUE
    JOIN organizations o ON o.id = om.organization_id
    WHERE u.normalized_email = lower(trim(${sqlLiteral(params.adminEmail)}))
      AND om.role = 'ADMIN'
    ORDER BY (o.name = ${sqlLiteral(params.primaryOrgName)}) DESC, o.created_at ASC
    LIMIT 1;
  `;
  const lookupOut = runPsql(pgContainer, lookupSql);
  if (!lookupOut) {
    throw new Error(
      `Bootstrapped admin "${params.adminEmail}" not found in "${pgContainer}". Ensure stockguard-e2e stack is healthy.`,
    );
  }
  const [adminUserId, primaryOrgId, resolvedPrimaryOrgName, primaryOrgCurrency, primaryOrgTimezone] =
    lookupOut.split('|');
  assertUuid(adminUserId, 'adminUserId');
  assertUuid(primaryOrgId, 'primaryOrgId');

  const secondaryOrgName = `E2E Beta Corp ${params.runId}`;
  const viewerCreds = {
    email: `e2e-viewer-${params.runId}@stockguard-e2e.local`,
    password: generateEphemeralPassword(),
  };
  const operatorCreds = {
    email: `e2e-operator-${params.runId}@stockguard-e2e.local`,
    password: generateEphemeralPassword(),
  };
  const managerCreds = {
    email: `e2e-manager-${params.runId}@stockguard-e2e.local`,
    password: generateEphemeralPassword(),
  };
  const tenantBAdminCreds = {
    email: `e2e-tenantb-${params.runId}@stockguard-e2e.local`,
    password: generateEphemeralPassword(),
  };

  // Provision second isolated organization, RBAC users, and grant bootstrap admin dual-org visibility
  const provisionSql = `
    CREATE EXTENSION IF NOT EXISTS pgcrypto;

    WITH sec_org AS (
      INSERT INTO organizations (name, default_currency, timezone)
      VALUES (${sqlLiteral(secondaryOrgName)}, 'EUR', 'UTC')
      RETURNING id
    ),
    ins_viewer AS (
      INSERT INTO users (email, normalized_email, password_hash, active)
      VALUES (${sqlLiteral(viewerCreds.email)}, lower(trim(${sqlLiteral(viewerCreds.email)})), crypt(${sqlLiteral(viewerCreds.password)}, gen_salt('bf', 10)), TRUE)
      RETURNING id
    ),
    ins_operator AS (
      INSERT INTO users (email, normalized_email, password_hash, active)
      VALUES (${sqlLiteral(operatorCreds.email)}, lower(trim(${sqlLiteral(operatorCreds.email)})), crypt(${sqlLiteral(operatorCreds.password)}, gen_salt('bf', 10)), TRUE)
      RETURNING id
    ),
    ins_manager AS (
      INSERT INTO users (email, normalized_email, password_hash, active)
      VALUES (${sqlLiteral(managerCreds.email)}, lower(trim(${sqlLiteral(managerCreds.email)})), crypt(${sqlLiteral(managerCreds.password)}, gen_salt('bf', 10)), TRUE)
      RETURNING id
    ),
    ins_tenant_b AS (
      INSERT INTO users (email, normalized_email, password_hash, active)
      VALUES (${sqlLiteral(tenantBAdminCreds.email)}, lower(trim(${sqlLiteral(tenantBAdminCreds.email)})), crypt(${sqlLiteral(tenantBAdminCreds.password)}, gen_salt('bf', 10)), TRUE)
      RETURNING id
    ),
    m_admin_sec AS (
      INSERT INTO organization_memberships (organization_id, user_id, role, active)
      SELECT sec_org.id, ${sqlLiteral(adminUserId)}::uuid, 'ADMIN', TRUE FROM sec_org
    ),
    m_viewer AS (
      INSERT INTO organization_memberships (organization_id, user_id, role, active)
      SELECT ${sqlLiteral(primaryOrgId)}::uuid, ins_viewer.id, 'VIEWER', TRUE FROM ins_viewer
    ),
    m_operator AS (
      INSERT INTO organization_memberships (organization_id, user_id, role, active)
      SELECT ${sqlLiteral(primaryOrgId)}::uuid, ins_operator.id, 'OPERATOR', TRUE FROM ins_operator
    ),
    m_manager AS (
      INSERT INTO organization_memberships (organization_id, user_id, role, active)
      SELECT ${sqlLiteral(primaryOrgId)}::uuid, ins_manager.id, 'MANAGER', TRUE FROM ins_manager
    ),
    m_tenant_b AS (
      INSERT INTO organization_memberships (organization_id, user_id, role, active)
      SELECT sec_org.id, ins_tenant_b.id, 'ADMIN', TRUE FROM sec_org, ins_tenant_b
    )
    SELECT sec_org.id, ins_viewer.id, ins_operator.id, ins_manager.id, ins_tenant_b.id
    FROM sec_org, ins_viewer, ins_operator, ins_manager, ins_tenant_b;
  `;

  const provisionOut = runPsql(pgContainer, provisionSql);
  const [secondaryOrgId, viewerId, operatorId, managerId, tenantBAdminId] = provisionOut
    .split('\n')
    .filter(Boolean)
    .pop()!
    .split('|');

  assertUuid(secondaryOrgId, 'secondaryOrgId');
  assertUuid(viewerId, 'viewerId');
  assertUuid(operatorId, 'operatorId');
  assertUuid(managerId, 'managerId');
  assertUuid(tenantBAdminId, 'tenantBAdminId');

  return {
    runId: params.runId,
    baseUrl: params.baseUrl,
    pgContainer,
    primaryOrgId,
    primaryOrgName: resolvedPrimaryOrgName,
    primaryOrgCurrency,
    primaryOrgTimezone,
    secondaryOrgId,
    secondaryOrgName,
    users: {
      admin: { id: adminUserId, email: params.adminEmail, password: params.adminPassword },
      viewer: { id: viewerId, email: viewerCreds.email, password: viewerCreds.password },
      operator: { id: operatorId, email: operatorCreds.email, password: operatorCreds.password },
      manager: { id: managerId, email: managerCreds.email, password: managerCreds.password },
      tenantBAdmin: { id: tenantBAdminId, email: tenantBAdminCreds.email, password: tenantBAdminCreds.password },
    },
  };
}

export function expireActiveReservationForOrder(pgContainer: string, orderId: string): void {
  assertUuid(orderId, 'orderId');
  const sql = `
    UPDATE reservations
    SET expires_at = NOW() - INTERVAL '10 seconds'
    WHERE order_id = ${sqlLiteral(orderId)}::uuid
      AND status = 'ACTIVE';
  `;
  runPsql(pgContainer, sql);
}

export function injectBalanceMismatch(
  pgContainer: string,
  organizationId: string,
  sku: string,
  warehouseCode: string,
  deltaOnHand: string,
): { onHand: string; reserved: string } {
  assertUuid(organizationId, 'organizationId');
  if (!/^-?\d+(\.\d{1,4})?$/.test(deltaOnHand)) {
    throw new Error(`Invalid decimal delta: ${deltaOnHand}`);
  }
  const sql = `
    UPDATE inventory_balances ib
    SET on_hand = ib.on_hand + (${deltaOnHand})::numeric(19,4),
        updated_at = NOW()
    FROM products p, warehouses w
    WHERE ib.organization_id = ${sqlLiteral(organizationId)}::uuid
      AND p.organization_id = ib.organization_id
      AND p.id = ib.product_id
      AND p.normalized_sku = upper(trim(${sqlLiteral(sku)}))
      AND w.organization_id = ib.organization_id
      AND w.id = ib.warehouse_id
      AND w.normalized_code = upper(trim(${sqlLiteral(warehouseCode)}))
    RETURNING trim(trailing '.' from trim(trailing '0' from ib.on_hand::text)),
              ib.reserved::text;
  `;
  const row = runPsql(pgContainer, sql);
  if (!row) {
    throw new Error(`No inventory_balances row found for ${sku} @ ${warehouseCode}`);
  }
  const [onHand, reserved] = row.split('|');
  return { onHand, reserved };
}

export function getPersistedBalance(
  pgContainer: string,
  organizationId: string,
  sku: string,
  warehouseCode: string,
): { onHand: number; reserved: number; available: number } | null {
  assertUuid(organizationId, 'organizationId');
  const sql = `
    SELECT ib.on_hand, ib.reserved, (ib.on_hand - ib.reserved)
    FROM inventory_balances ib
    JOIN products p ON p.id = ib.product_id AND p.organization_id = ib.organization_id
    JOIN warehouses w ON w.id = ib.warehouse_id AND w.organization_id = ib.organization_id
    WHERE ib.organization_id = ${sqlLiteral(organizationId)}::uuid
      AND p.normalized_sku = upper(trim(${sqlLiteral(sku)}))
      AND w.normalized_code = upper(trim(${sqlLiteral(warehouseCode)}));
  `;
  const row = runPsql(pgContainer, sql);
  if (!row) return null;
  const [onHand, reserved, available] = row.split('|').map(Number);
  return { onHand, reserved, available };
}

export function resetOrgLocalization(
  pgContainer: string,
  organizationId: string,
  defaultCurrency = 'USD',
  timezone = 'Asia/Kolkata',
): void {
  assertUuid(organizationId, 'organizationId');
  const sql = `
    UPDATE organizations
    SET default_currency = ${sqlLiteral(defaultCurrency)},
        timezone = ${sqlLiteral(timezone)},
        updated_at = NOW()
    WHERE id = ${sqlLiteral(organizationId)}::uuid;
  `;
  runPsql(pgContainer, sql);
}

export function teardownRunFixtures(state: E2ERunState): void {
  const e2eUserIds = [
    state.users.viewer.id,
    state.users.operator.id,
    state.users.manager.id,
    state.users.tenantBAdmin.id,
  ];
  const uuidListSql = e2eUserIds.map((id) => `${sqlLiteral(assertUuid(id, 'teardown user'))}::uuid`).join(', ');

  const sql = `
    UPDATE organizations
    SET default_currency = ${sqlLiteral(state.primaryOrgCurrency)},
        timezone = ${sqlLiteral(state.primaryOrgTimezone)},
        updated_at = NOW()
    WHERE id = ${sqlLiteral(state.primaryOrgId)}::uuid;

    UPDATE auth_sessions
    SET revoked = TRUE,
        revoked_at = COALESCE(revoked_at, NOW()),
        revocation_reason = COALESCE(revocation_reason, 'E2E_TEARDOWN')
    WHERE user_id IN (${uuidListSql})
      AND revoked = FALSE;

    UPDATE organization_memberships
    SET active = FALSE, updated_at = NOW()
    WHERE organization_id = ${sqlLiteral(state.secondaryOrgId)}::uuid
       OR user_id IN (${uuidListSql});

    UPDATE users
    SET active = FALSE, updated_at = NOW()
    WHERE id IN (${uuidListSql});
  `;
  runPsql(state.pgContainer, sql);
}
