export interface Product {
  id: string;
  organizationId: string;
  sku: string;
  normalizedSku?: string;
  name: string;
  description?: string | null;
  baseUom: string;
  allowFractional: boolean;
  reorderThreshold?: string | null;
  active: boolean;
  hasUsageHistory?: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface CreateProductRequest {
  sku: string;
  name: string;
  description?: string;
  baseUom?: string;
  allowFractional?: boolean;
  reorderThreshold?: string | null;
}

export interface UpdateProductRequest {
  name: string;
  description?: string;
  baseUom?: string;
  allowFractional?: boolean;
  reorderThreshold?: string | null;
}
