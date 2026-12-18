import { CurrentEmployee, GlobalCapability } from './auth.models';
export interface NavigationItem {
  label: string;
  path: string;
  icon: string;
  roles: readonly string[];
  alternativeGrant?: GlobalCapability;
  capabilitiesAny?: readonly GlobalCapability[];
}
export interface NavigationGroup { label: string; items: readonly NavigationItem[] }

const EVERYONE = ['SUPER_ADMIN', 'INVENTORY_MANAGER', 'PROCUREMENT_MANAGER', 'WAREHOUSE_STAFF', 'SALES_MANAGER', 'AUDITOR'];
const INVENTORY = ['SUPER_ADMIN', 'INVENTORY_MANAGER', 'PROCUREMENT_MANAGER', 'WAREHOUSE_STAFF', 'SALES_MANAGER', 'AUDITOR'];
const PROCUREMENT = ['SUPER_ADMIN', 'PROCUREMENT_MANAGER', 'INVENTORY_MANAGER', 'WAREHOUSE_STAFF', 'AUDITOR'];
const ADMIN = ['SUPER_ADMIN'];

export const NAV_GROUPS: readonly NavigationGroup[] = [
  { label: 'Overview', items: [
    { label: 'Dashboard', path: '/dashboard', icon: 'space_dashboard', roles: EVERYONE },
    { label: 'Alerts', path: '/alerts', icon: 'notifications', roles: EVERYONE },
  ] },
  { label: 'Catalog', items: [
    { label: 'Products', path: '/products', icon: 'inventory_2', roles: EVERYONE },
    { label: 'Categories', path: '/categories', icon: 'category', roles: EVERYONE },
    { label: 'Suppliers', path: '/suppliers', icon: 'local_shipping', roles: [], capabilitiesAny: ['SUPPLIER_MANAGE', 'CATALOGUE_READ'] },
    { label: 'Supplier offers', path: '/supplier-offers', icon: 'request_quote', roles: [], capabilitiesAny: ['SUPPLIER_MANAGE', 'COMMERCIAL_READ', 'PURCHASE_COST_READ'] },
    { label: 'Warehouses', path: '/warehouses', icon: 'warehouse', roles: ['SUPER_ADMIN', 'INVENTORY_MANAGER', 'PROCUREMENT_MANAGER', 'WAREHOUSE_STAFF', 'SALES_MANAGER', 'AUDITOR'] },
  ] },
  { label: 'Operations', items: [
    { label: 'Inventory', path: '/inventory', icon: 'shelves', roles: INVENTORY },
    { label: 'Purchase orders', path: '/purchase-orders', icon: 'shopping_bag', roles: INVENTORY, alternativeGrant: 'PURCHASE_COST_READ' },
    { label: 'Goods receipts', path: '/goods-receipts', icon: 'move_to_inbox', roles: PROCUREMENT },
    { label: 'Customers', path: '/customers', icon: 'group', roles: [], capabilitiesAny: ['CUSTOMER_MANAGE'] },
    { label: 'Sales orders', path: '/sales-orders', icon: 'receipt_long', roles: INVENTORY, alternativeGrant: 'SELLING_PRICE_READ' },
    { label: 'Stock transfers', path: '/warehouse-transfers', icon: 'swap_horiz', roles: INVENTORY },
    { label: 'Stock adjustments', path: '/stock-adjustments', icon: 'tune', roles: INVENTORY },
  ] },
  { label: 'Control', items: [
    { label: 'Reports', path: '/reports', icon: 'summarize', roles: EVERYONE },
    { label: 'Employees', path: '/employees', icon: 'badge', roles: ADMIN },
    { label: 'Audit history', path: '/audit', icon: 'history', roles: ADMIN },
    { label: 'Settings', path: '/settings', icon: 'settings', roles: EVERYONE },
  ] },
];

export function navigationForRoles(roleCodes: readonly string[], globalCapabilities: readonly GlobalCapability[] = []): NavigationGroup[] {
  const roles = new Set(roleCodes);
  const capabilities = new Set(globalCapabilities);
  return NAV_GROUPS.map((group) => ({ ...group, items: group.items.filter((item) => {
    if (item.capabilitiesAny) return item.capabilitiesAny.some((capability) => capabilities.has(capability));
    return item.roles.some((role) => roles.has(role))
      || (item.alternativeGrant && capabilities.has(item.alternativeGrant));
  }) }))
    .filter((group) => group.items.length > 0);
}

// Global grants arrive separately from warehouse assignments in the session snapshot.
export function navigationForEmployee(employee: CurrentEmployee | null): NavigationGroup[] {
  const roles = employee?.roles.filter(scope => scope.role === 'SUPER_ADMIN'
    ? scope.warehouseId === null : !!scope.warehouseId).map(scope => scope.role) ?? [];
  const groups = navigationForRoles(roles, employee?.globalCapabilities);
  return employee?.restrictedAccount
    ? groups.map(group => ({ ...group, items: group.items.filter(item => item.path !== '/settings') }))
      .filter(group => group.items.length > 0)
    : groups;
}

export function canOpenModule(roleCodes: readonly string[], module: string, globalCapabilities: readonly GlobalCapability[] = []): boolean {
  const path = `/${module}`;
  return navigationForRoles(roleCodes, globalCapabilities).some((group) => group.items.some((item) => item.path === path));
}
