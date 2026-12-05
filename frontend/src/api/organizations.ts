import { apiClient } from './client';
import type {
  AddMemberRequest,
  OrganizationMember,
  OrganizationSettingsResponse,
  UpdateMemberRoleRequest,
  UpdateOrganizationSettingsRequest,
} from '../types/organization';

export async function getOrganizationSettingsApi(signal?: AbortSignal): Promise<OrganizationSettingsResponse> {
  return apiClient<OrganizationSettingsResponse>('/api/organizations/current/settings', { signal });
}

export async function updateOrganizationSettingsApi(
  data: UpdateOrganizationSettingsRequest
): Promise<OrganizationSettingsResponse> {
  return apiClient<OrganizationSettingsResponse>('/api/organizations/current/settings', {
    method: 'PATCH',
    body: JSON.stringify(data),
  });
}

export async function getMembershipsApi(signal?: AbortSignal): Promise<OrganizationMember[]> {
  return apiClient<OrganizationMember[]>('/api/organizations/current/memberships', { signal });
}

export async function addMemberApi(data: AddMemberRequest): Promise<OrganizationMember> {
  return apiClient<OrganizationMember>('/api/organizations/current/members', {
    method: 'POST',
    body: JSON.stringify(data),
  });
}

export async function updateMemberRoleApi(targetUserId: string, data: UpdateMemberRoleRequest): Promise<OrganizationMember> {
  return apiClient<OrganizationMember>(`/api/organizations/current/members/${targetUserId}/role`, {
    method: 'PUT',
    body: JSON.stringify(data),
  });
}

export async function deactivateMemberApi(targetUserId: string): Promise<{ message: string }> {
  return apiClient<{ message: string }>(`/api/organizations/current/members/${targetUserId}`, {
    method: 'DELETE',
  });
}
