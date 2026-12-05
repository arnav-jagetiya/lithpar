import type { Role } from './auth';

export interface OrganizationMember {
  id: string;
  organizationId: string;
  userId: string;
  role: Role;
  active: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface AddMemberRequest {
  userId: string;
  role: Role;
}

export interface UpdateMemberRoleRequest {
  role: Role;
}

export interface OrganizationSettingsResponse {
  id: string;
  name: string;
  defaultCurrency: string;
  timezone: string;
  updatedAt: string;
}

export interface UpdateOrganizationSettingsRequest {
  defaultCurrency: string;
  timezone: string;
}
