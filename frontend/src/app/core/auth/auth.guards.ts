import { CanActivateFn, CanMatchFn, RedirectCommand, Router } from '@angular/router';
import { inject } from '@angular/core';
import { map } from 'rxjs';
import { AuthService } from './auth.service';
import { authorizedWarehouseIds, canManageSuppliers, canReadSupplierOffers, canReadSuppliers, inventoryWarehouseIds, isGlobalSuperAdmin } from './auth.models';
import { navigationForEmployee } from './navigation-access';

const rejectedRestoration = Symbol('rejected session restoration');

export const authenticatedGuard: CanActivateFn = (_route, state) => {
  const auth = inject(AuthService);
  const router = inject(Router);
  return auth.restoreSession().pipe(map((valid) => valid
    ? true
    : new RedirectCommand(router.createUrlTree(['/auth/login'], { queryParams: { returnUrl: state.url } }),
      { info: rejectedRestoration })));
};

export const employeeAdminGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  return isGlobalSuperAdmin(auth.currentEmployee()) ? true : inject(Router).createUrlTree(['/dashboard']);
};

export const accountActionsGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  return employee?.restrictedAccount ? inject(Router).createUrlTree(['/dashboard']) : true;
};

export const guestOnlyGuard: CanMatchFn = () => {
  const auth = inject(AuthService);
  const router = inject(Router);
  if (router.currentNavigation()?.extras.info === rejectedRestoration) return true;
  if (auth.accessToken()) return router.createUrlTree(['/dashboard']);
  return auth.restoreSession().pipe(map((valid) => valid ? router.createUrlTree(['/dashboard']) : true));
};

function moduleAccess(module: string) {
  const groups = navigationForEmployee(inject(AuthService).currentEmployee());
  return groups.some(group => group.items.some(item => item.path === '/' + module))
    ? true : inject(Router).createUrlTree(['/dashboard']);
}

export const moduleNavigationGuard: CanActivateFn = route => moduleAccess(route.paramMap.get('module') ?? '');

export const dashboardLandingGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  if (isGlobalSuperAdmin(employee) || inventoryWarehouseIds(employee).length) return true;
  const grants = employee?.globalCapabilities;
  const home = grants?.includes('PURCHASE_COST_READ') ? '/purchase-orders'
    : grants?.includes('SELLING_PRICE_READ') ? '/sales-orders'
    : canReadSuppliers(employee) ? '/suppliers' : null;
  return home ? inject(Router).createUrlTree([home]) : true;
};

export const supplierReadGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  return canReadSuppliers(employee) ? true : inject(Router).createUrlTree(['/dashboard']);
};

export const supplierManageGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  const router = inject(Router);
  return canManageSuppliers(auth.currentEmployee()) ? true : router.createUrlTree(['/suppliers']);
};

export const supplierOffersReadGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  return canReadSupplierOffers(employee) ? true : inject(Router).createUrlTree(['/dashboard']);
};

export const procurementReadGuard: CanActivateFn = () => moduleAccess('purchase-orders');

export const procurementManageGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  return employee?.globalCapabilities?.includes('PURCHASE_COST_MANAGE')
    ? true : inject(Router).createUrlTree(['/purchase-orders']);
};

export const receiptCreateGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  return employee?.roles.some((scope) => ['SUPER_ADMIN', 'INVENTORY_MANAGER', 'PROCUREMENT_MANAGER', 'WAREHOUSE_STAFF'].includes(scope.role))
    ? true : inject(Router).createUrlTree(['/goods-receipts']);
};

export const customerReadGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  return employee?.globalCapabilities?.includes('CUSTOMER_MANAGE') ? true : inject(Router).createUrlTree(['/dashboard']);
};
export const salesReadGuard: CanActivateFn = () => moduleAccess('sales-orders');
export const salesManageGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  return employee?.globalCapabilities?.includes('SELLING_PRICE_MANAGE') ? true : inject(Router).createUrlTree(['/sales-orders']);
};
export const salesDispatchGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  return employee?.roles.some(scope => scope.role==='SUPER_ADMIN' && scope.warehouseId===null || scope.role==='INVENTORY_MANAGER' && scope.warehouseId!==null)
    ? true : inject(Router).createUrlTree(['/sales-orders']);
};

export const warehouseReadGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  return isGlobalSuperAdmin(employee) || authorizedWarehouseIds(employee).length > 0
    ? true : inject(Router).createUrlTree(['/dashboard']);
};

export const warehouseManageGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  return isGlobalSuperAdmin(employee) ? true : inject(Router).createUrlTree(['/warehouses']);
};

export const inventoryReadGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  return (isGlobalSuperAdmin(employee) || inventoryWarehouseIds(employee).length > 0)
    ? true : inject(Router).createUrlTree(['/dashboard']);
};

export const stockOperationsReadGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  return isGlobalSuperAdmin(employee) || inventoryWarehouseIds(employee).length > 0
    ? true : inject(Router).createUrlTree(['/dashboard']);
};

export const stockOperationsManageGuard: CanActivateFn = () => {
  const employee = inject(AuthService).currentEmployee();
  const canManage = isGlobalSuperAdmin(employee) || employee?.roles.some(scope => scope.role === 'INVENTORY_MANAGER' && scope.warehouseId !== null);
  return canManage ? true : inject(Router).createUrlTree(['/dashboard']);
};
