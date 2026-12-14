import { CurrentEmployee } from '../../core/auth/auth.models';

export type DashboardDecimal = number | string | null;

export interface DashboardSummary {
  activeProducts: number;
  inventoryValuation: DashboardDecimal;
  lowStockProducts: number;
  outOfStockProducts: number;
  pendingPurchaseOrders: number;
  pendingSalesOrders: number;
  pendingApprovals: number;
  pendingTransfers: number;
  monthlyPurchases: { month: string; total: DashboardDecimal }[];
  monthlySales: { month: string; total: DashboardDecimal }[];
  warehouseValuations: { warehouseId: string; warehouseName: string; inventoryValuation: DashboardDecimal }[];
  recentActivity: { movementId: string; movementType: string; productName: string; warehouseName: string; occurredAt: string }[];
}

export type DashboardWarehouseScope =
  | { kind: 'organization' }
  | { kind: 'warehouses'; warehouseIds: string[] }
  | { kind: 'none' };

export function dashboardWarehouseScope(employee: CurrentEmployee | null): DashboardWarehouseScope {
  const roles = employee?.roles ?? [];
  if (roles.some((scope) => scope.role === 'SUPER_ADMIN' && scope.warehouseId === null)) return { kind: 'organization' };
  const warehouseIds = [...new Set(roles.flatMap((scope) => scope.warehouseId ? [scope.warehouseId] : []))];
  return warehouseIds.length ? { kind: 'warehouses', warehouseIds } : { kind: 'none' };
}

export interface AlertPage {
  content: { type: string; resourceId: string; warehouseId: string; title: string; detail: string; occurredAt: string }[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}
