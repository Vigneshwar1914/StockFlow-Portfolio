export interface AccessTokenResponse {
  accessToken: string;
  tokenType: 'Bearer';
  expiresIn: number;
}

export interface RoleScope {
  role: string;
  warehouseId: string | null;
}

export interface CurrentEmployee {
  id: string;
  employeeCode: string;
  email: string;
  firstName: string | null;
  lastName: string | null;
  roles: RoleScope[];
  globalCapabilities?: readonly GlobalCapability[];
  restrictedAccount?: boolean;
}

export type GlobalCapability =
  | 'CATEGORY_MANAGE' | 'PRODUCT_MANAGE' | 'BARCODE_CONVERSION_MANAGE' | 'SELLING_PRICE_READ'
  | 'SELLING_PRICE_MANAGE' | 'PURCHASE_COST_READ' | 'PURCHASE_COST_MANAGE' | 'SUPPLIER_MANAGE'
  | 'CATALOGUE_READ' | 'COMMERCIAL_READ' | 'CUSTOMER_MANAGE';

export function isGlobalSuperAdmin(employee: CurrentEmployee | null | undefined): boolean {
  return employee?.roles.some((scope) => scope.role === 'SUPER_ADMIN' && scope.warehouseId === null) ?? false;
}

export function authorizedWarehouseIds(employee: CurrentEmployee | null | undefined): string[] {
  if (isGlobalSuperAdmin(employee)) return [];
  return [...new Set(employee?.roles.flatMap((scope) => scope.warehouseId ? [scope.warehouseId] : []) ?? [])];
}

export function inventoryWarehouseIds(employee: CurrentEmployee | null | undefined): string[] {
  if (isGlobalSuperAdmin(employee)) return [];
  const inventoryRoles = new Set(['INVENTORY_MANAGER', 'PROCUREMENT_MANAGER', 'WAREHOUSE_STAFF', 'SALES_MANAGER', 'AUDITOR']);
  return [...new Set(employee?.roles.flatMap((scope) => inventoryRoles.has(scope.role) && scope.warehouseId ? [scope.warehouseId] : []) ?? [])];
}

export function canReadInventoryCosts(employee: CurrentEmployee | null | undefined): boolean {
  return isGlobalSuperAdmin(employee) || (employee?.globalCapabilities?.includes('PURCHASE_COST_READ') ?? false);
}

export function canReadSuppliers(employee: CurrentEmployee | null | undefined): boolean {
  return canManageSuppliers(employee) || hasGlobalCapability(employee, 'CATALOGUE_READ');
}

export function canManageSuppliers(employee: CurrentEmployee | null | undefined): boolean {
  return hasGlobalCapability(employee, 'SUPPLIER_MANAGE');
}

export function canReadSupplierOffers(employee: CurrentEmployee | null | undefined): boolean {
  return canManageSuppliers(employee)
    || hasGlobalCapability(employee, 'COMMERCIAL_READ')
    || hasGlobalCapability(employee, 'PURCHASE_COST_READ');
}

/** UI visibility only; backend GSTIN authorization remains a separate policy. */
export function canSeeSupplierGstin(employee: CurrentEmployee | null | undefined): boolean {
  return canManageSuppliers(employee);
}

function hasGlobalCapability(employee: CurrentEmployee | null | undefined, capability: GlobalCapability): boolean {
  return employee?.globalCapabilities?.includes(capability) ?? false;
}

export interface LoginCredentials {
  email: string;
  password: string;
}
