export interface Warehouse {
  id: string;
  organizationId: string;
  code: string;
  normalizedCode?: string;
  name: string;
  location?: string | null;
  priority: number;
  active: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface CreateWarehouseRequest {
  code: string;
  name: string;
  location?: string;
  priority: number;
}

export interface UpdateWarehouseRequest {
  name: string;
  location?: string;
  priority: number;
}
