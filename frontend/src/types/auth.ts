export type Role = 'ADMIN' | 'MANAGER' | 'OPERATOR' | 'VIEWER';

export interface UserSummary {
  id: string;
  email: string;
  fullName: string;
  active: boolean;
}

export interface OrganizationSummary {
  id: string;
  name: string;
  role: Role;
  defaultCurrency?: string;
  timezone?: string;
}

export interface OrganizationMembershipSummary {
  organizationId: string;
  organizationName: string;
  role: Role;
  defaultCurrency?: string;
  timezone?: string;
}

export interface UserMeResponse {
  id: string;
  email: string;
  fullName: string;
  active: boolean;
  memberships: OrganizationMembershipSummary[];
}

export interface AuthTokenResponse {
  accessToken: string;
  tokenType: string;
  expiresIn?: number;
  expiresInSeconds?: number;
  user: UserSummary;
  availableOrganizations?: OrganizationSummary[];
  organizations?: OrganizationSummary[];
}

export interface SwitchOrgResponse {
  organizationId: string;
  organizationName: string;
  role: Role;
  defaultCurrency?: string;
  timezone?: string;
  permissions: string[];
}

export interface RegisterRequest {
  fullName: string;
  email: string;
  password: string;
  organizationName: string;
}
