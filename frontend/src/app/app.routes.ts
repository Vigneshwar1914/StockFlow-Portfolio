import { CanDeactivateFn, Routes } from '@angular/router';
import { accountActionsGuard, authenticatedGuard, dashboardLandingGuard, employeeAdminGuard, guestOnlyGuard, moduleNavigationGuard, supplierManageGuard, supplierOffersReadGuard, supplierReadGuard, warehouseReadGuard, warehouseManageGuard, inventoryReadGuard, procurementReadGuard, procurementManageGuard, receiptCreateGuard, customerReadGuard, salesReadGuard, salesManageGuard, salesDispatchGuard, stockOperationsReadGuard, stockOperationsManageGuard } from './core/auth/auth.guards';
import { catalogueUnsavedGuard } from './features/catalogue/catalogue-unsaved.guard';
import { warehouseUnsavedGuard } from './features/warehouses/warehouse-unsaved.guard';
import { procurementUnsavedGuard } from './features/procurement/procurement-unsaved.guard';
import { customerFormUnsavedGuard } from './features/customers/customer-form-unsaved.guard';
import { salesOrderUnsavedGuard } from './features/sales/sales-order-unsaved.guard';
import { employeeUnsavedGuard } from './features/employees/employee-unsaved.guard';
import { settingsUnsavedGuard } from './features/settings/settings-unsaved.guard';
import { supplierFormUnsavedGuard } from './features/suppliers/supplier-form-unsaved.guard';

const stockDraftGuard: CanDeactivateFn<import('./features/stock-operations/stock-operations-page.component').StockOperationsPageComponent> = component => component.canDeactivate();

export const routes: Routes = [
  { path: 'auth/login', canMatch: [guestOnlyGuard], loadComponent: () => import('./features/auth/auth-page.component').then((m) => m.AuthPageComponent), data: { mode: 'login' } },
  { path: 'auth/forgot-password', canMatch: [guestOnlyGuard], loadComponent: () => import('./features/auth/auth-page.component').then((m) => m.AuthPageComponent), data: { mode: 'forgot' } },
  { path: 'auth/activation-request', canMatch: [guestOnlyGuard], loadComponent: () => import('./features/auth/auth-page.component').then((m) => m.AuthPageComponent), data: { mode: 'activation-request' } },
  { path: 'auth/recovery-sent', loadComponent: () => import('./features/auth/auth-page.component').then((m) => m.AuthPageComponent), data: { mode: 'recovery-sent' } },
  { path: 'auth/reset-password', loadComponent: () => import('./features/auth/auth-page.component').then((m) => m.AuthPageComponent), data: { mode: 'reset-password' } },
  { path: 'auth/reset-success', loadComponent: () => import('./features/auth/auth-page.component').then((m) => m.AuthPageComponent), data: { mode: 'reset-success' } },
  { path: 'auth/change-password-done', loadComponent: () => import('./features/auth/auth-page.component').then((m) => m.AuthPageComponent), data: { mode: 'change-password-done' } },
  { path: 'auth/activate', loadComponent: () => import('./features/auth/auth-page.component').then((m) => m.AuthPageComponent), data: { mode: 'activate' } },
  { path: 'auth/activation-success', loadComponent: () => import('./features/auth/auth-page.component').then((m) => m.AuthPageComponent), data: { mode: 'activation-success' } },
  { path: 'auth/link-error', loadComponent: () => import('./features/auth/auth-page.component').then((m) => m.AuthPageComponent), data: { mode: 'link-error' } },
  {
    path: '',
    canActivate: [authenticatedGuard],
    loadComponent: () => import('./layout/app-shell.component').then((m) => m.AppShellComponent),
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'dashboard' },
      { path: 'dashboard', canActivate: [dashboardLandingGuard], loadComponent: () => import('./features/dashboard/dashboard-page.component').then((m) => m.DashboardPageComponent), data: { title: 'Operations dashboard' } },
      { path: 'alerts', loadComponent: () => import('./features/alerts/alerts-page.component').then((m) => m.AlertsPageComponent) },
      { path: 'employees', canActivate: [employeeAdminGuard], loadComponent: () => import('./features/employees/employee-list.component').then(m => m.EmployeeListComponent), data: { title: 'Employee management' } },
      { path: 'employees/new', canActivate: [employeeAdminGuard], canDeactivate: [employeeUnsavedGuard], loadComponent: () => import('./features/employees/employee-create.component').then(m => m.EmployeeCreateComponent), data: { title: 'Create employee' } },
      { path: 'employees/:id/access', canActivate: [employeeAdminGuard], canDeactivate: [employeeUnsavedGuard], loadComponent: () => import('./features/employees/employee-access.component').then(m => m.EmployeeAccessComponent), data: { title: 'Manage employee access' } },
      { path: 'employees/:id', canActivate: [employeeAdminGuard], canDeactivate: [employeeUnsavedGuard], loadComponent: () => import('./features/employees/employee-details.component').then(m => m.EmployeeDetailsComponent), data: { title: 'Employee details' } },
      { path: 'reports', canActivate: [inventoryReadGuard], loadComponent: () => import('./features/reports/reports-page.component').then((m) => m.ReportsPageComponent), data: { title: 'Reports' } },
      { path: 'audit', canActivate: [employeeAdminGuard], loadComponent: () => import('./features/audit/audit-page.component').then((m) => m.AuditPageComponent), data: { title: 'Audit history' } },
      { path: 'settings', canActivate: [accountActionsGuard], canDeactivate: [settingsUnsavedGuard], loadComponent: () => import('./features/settings/settings-page.component').then((m) => m.SettingsPageComponent), data: { title: 'Settings' } },
      { path: 'change-password', canActivate: [accountActionsGuard], loadComponent: () => import('./features/auth/auth-page.component').then((m) => m.AuthPageComponent), data: { mode: 'change-password', title: 'Change password' } },
      { path: 'products', loadComponent: () => import('./features/catalogue/catalogue-page.component').then((m) => m.CataloguePageComponent), data: { title: 'Products' } },
      { path: 'products/new', canDeactivate: [catalogueUnsavedGuard], loadComponent: () => import('./features/catalogue/catalogue-page.component').then((m) => m.CataloguePageComponent), data: { title: 'Add product' } },
      { path: 'products/:id/edit', canDeactivate: [catalogueUnsavedGuard], loadComponent: () => import('./features/catalogue/catalogue-page.component').then((m) => m.CataloguePageComponent), data: { title: 'Edit product' } },
      { path: 'products/:id', loadComponent: () => import('./features/catalogue/catalogue-page.component').then((m) => m.CataloguePageComponent), data: { title: 'Product details' } },
      { path: 'categories', loadComponent: () => import('./features/catalogue/catalogue-page.component').then((m) => m.CataloguePageComponent), data: { title: 'Categories' } },
      { path: 'categories/new', canDeactivate: [catalogueUnsavedGuard], loadComponent: () => import('./features/catalogue/catalogue-page.component').then((m) => m.CataloguePageComponent), data: { title: 'Add category' } },
      { path: 'categories/:id/edit', canDeactivate: [catalogueUnsavedGuard], loadComponent: () => import('./features/catalogue/catalogue-page.component').then((m) => m.CataloguePageComponent), data: { title: 'Edit category' } },
      { path: 'suppliers', canActivate: [supplierReadGuard], loadComponent: () => import('./features/suppliers/supplier-list.component').then((m) => m.SupplierListComponent), data: { title: 'Suppliers' } },
      { path: 'suppliers/new', canActivate: [supplierManageGuard], canDeactivate: [supplierFormUnsavedGuard], loadComponent: () => import('./features/suppliers/supplier-form.component').then((m) => m.SupplierFormComponent), data: { title: 'Add supplier' } },
      { path: 'suppliers/:id/edit', canActivate: [supplierManageGuard], canDeactivate: [supplierFormUnsavedGuard], loadComponent: () => import('./features/suppliers/supplier-form.component').then((m) => m.SupplierFormComponent), data: { title: 'Edit supplier' } },
      { path: 'suppliers/:id', canActivate: [supplierReadGuard], loadComponent: () => import('./features/suppliers/supplier-details.component').then((m) => m.SupplierDetailsComponent), data: { title: 'Supplier details' } },
      { path: 'supplier-offers', canActivate: [supplierOffersReadGuard], loadComponent: () => import('./features/suppliers/supplier-offers.component').then((m) => m.SupplierOffersComponent), data: { title: 'Supplier offers' } },
      { path: 'purchase-orders', canActivate: [procurementReadGuard], loadComponent: () => import('./features/procurement/procurement-page.component').then((m) => m.ProcurementPageComponent), data: { title: 'Purchase orders' } },
      { path: 'purchase-orders/new', canActivate: [procurementManageGuard], canDeactivate: [procurementUnsavedGuard], loadComponent: () => import('./features/procurement/procurement-page.component').then((m) => m.ProcurementPageComponent), data: { title: 'Create purchase order' } },
      { path: 'purchase-orders/:id', canActivate: [procurementReadGuard], loadComponent: () => import('./features/procurement/procurement-page.component').then((m) => m.ProcurementPageComponent), data: { title: 'Purchase order details' } },
      { path: 'goods-receipts', canActivate: [procurementReadGuard], loadComponent: () => import('./features/procurement/procurement-page.component').then((m) => m.ProcurementPageComponent), data: { title: 'Goods receipts' } },
      { path: 'goods-receipts/new', canActivate: [receiptCreateGuard], canDeactivate: [procurementUnsavedGuard], loadComponent: () => import('./features/procurement/procurement-page.component').then((m) => m.ProcurementPageComponent), data: { title: 'Record goods receipt' } },
      { path: 'goods-receipts/:id', canActivate: [inventoryReadGuard], loadComponent: () => import('./features/procurement/procurement-page.component').then((m) => m.ProcurementPageComponent), data: { title: 'Goods receipt details' } },
      { path: 'customers', canActivate: [customerReadGuard], loadComponent: () => import('./features/customers/customer-list.component').then((m) => m.CustomerListComponent), data: { title: 'Customers' } },
      { path: 'customers/new', canActivate: [customerReadGuard], canDeactivate: [customerFormUnsavedGuard], loadComponent: () => import('./features/customers/customer-form.component').then((m) => m.CustomerFormComponent), data: { title: 'Add customer' } },
      { path: 'customers/:id/edit', canActivate: [customerReadGuard], canDeactivate: [customerFormUnsavedGuard], loadComponent: () => import('./features/customers/customer-form.component').then((m) => m.CustomerFormComponent), data: { title: 'Edit customer' } },
      { path: 'customers/:id', canActivate: [customerReadGuard], loadComponent: () => import('./features/customers/customer-details.component').then((m) => m.CustomerDetailsComponent), data: { title: 'Customer details' } },
      { path: 'sales-orders', canActivate: [salesReadGuard], loadComponent: () => import('./features/sales/sales-orders-page.component').then((m) => m.SalesOrdersPageComponent), data: { title: 'Sales orders' } },
      { path: 'sales-orders/new', canActivate: [salesManageGuard], canDeactivate: [salesOrderUnsavedGuard], loadComponent: () => import('./features/sales/sales-orders-page.component').then((m) => m.SalesOrdersPageComponent), data: { title: 'Create sales order' } },
      { path: 'sales-orders/:id/dispatch', canActivate: [salesDispatchGuard], canDeactivate: [salesOrderUnsavedGuard], loadComponent: () => import('./features/sales/sales-orders-page.component').then((m) => m.SalesOrdersPageComponent), data: { title: 'Dispatch sales order' } },
      { path: 'sales-orders/:id', canActivate: [salesReadGuard], loadComponent: () => import('./features/sales/sales-orders-page.component').then((m) => m.SalesOrdersPageComponent), data: { title: 'Sales order details' } },
      { path: 'warehouses', canActivate: [warehouseReadGuard], loadComponent: () => import('./features/warehouses/warehouse-page.component').then((m) => m.WarehousePageComponent), data: { title: 'Warehouses' } },
      { path: 'warehouses/new', canActivate: [warehouseManageGuard], canDeactivate: [warehouseUnsavedGuard], loadComponent: () => import('./features/warehouses/warehouse-page.component').then((m) => m.WarehousePageComponent), data: { title: 'Add warehouse' } },
      { path: 'warehouses/:id/edit', canActivate: [warehouseManageGuard], canDeactivate: [warehouseUnsavedGuard], loadComponent: () => import('./features/warehouses/warehouse-page.component').then((m) => m.WarehousePageComponent), data: { title: 'Edit warehouse' } },
      { path: 'warehouses/:id', canActivate: [warehouseReadGuard], loadComponent: () => import('./features/warehouses/warehouse-page.component').then((m) => m.WarehousePageComponent), data: { title: 'Warehouse details' } },
      { path: 'inventory', canActivate: [inventoryReadGuard], loadComponent: () => import('./features/inventory/inventory-page.component').then((m) => m.InventoryPageComponent), data: { title: 'Inventory' } },
      { path: 'inventory/movements', canActivate: [inventoryReadGuard], loadComponent: () => import('./features/inventory/inventory-page.component').then((m) => m.InventoryPageComponent), data: { title: 'Stock movement history' } },
      { path: 'inventory/:mappingId', canActivate: [inventoryReadGuard], loadComponent: () => import('./features/inventory/inventory-page.component').then((m) => m.InventoryPageComponent), data: { title: 'Stock details' } },
      { path: 'warehouse-transfers', canActivate: [stockOperationsReadGuard], loadComponent: () => import('./features/stock-operations/stock-operations-page.component').then(m => m.StockOperationsPageComponent), data: { title: 'Stock transfers', mode: 'transfers' } },
      { path: 'warehouse-transfers/new', canActivate: [stockOperationsManageGuard], canDeactivate: [stockDraftGuard], loadComponent: () => import('./features/stock-operations/stock-operations-page.component').then(m => m.StockOperationsPageComponent), data: { title: 'Create stock transfer', mode: 'transfer-create' } },
      { path: 'warehouse-transfers/:id', canActivate: [stockOperationsReadGuard], loadComponent: () => import('./features/stock-operations/stock-operations-page.component').then(m => m.StockOperationsPageComponent), data: { title: 'Transfer details', mode: 'transfer-detail' } },
      { path: 'stock-adjustments', canActivate: [inventoryReadGuard], loadComponent: () => import('./features/stock-operations/stock-operations-page.component').then(m => m.StockOperationsPageComponent), data: { title: 'Stock adjustments', mode: 'adjustments' } },
      { path: 'stock-adjustments/new', canActivate: [stockOperationsManageGuard], canDeactivate: [stockDraftGuard], loadComponent: () => import('./features/stock-operations/stock-operations-page.component').then(m => m.StockOperationsPageComponent), data: { title: 'Create stock adjustment', mode: 'adjustment-create' } },
      { path: 'stock-adjustments/opening/new', canActivate: [stockOperationsManageGuard], canDeactivate: [stockDraftGuard], loadComponent: () => import('./features/stock-operations/stock-operations-page.component').then(m => m.StockOperationsPageComponent), data: { title: 'Create opening stock request', mode: 'opening-create' } },
      { path: 'stock-adjustments/opening/:id', canActivate: [inventoryReadGuard], loadComponent: () => import('./features/stock-operations/stock-operations-page.component').then(m => m.StockOperationsPageComponent), data: { title: 'Opening stock details', mode: 'opening-detail' } },
      { path: 'stock-adjustments/:id', canActivate: [inventoryReadGuard], loadComponent: () => import('./features/stock-operations/stock-operations-page.component').then(m => m.StockOperationsPageComponent), data: { title: 'Adjustment details', mode: 'adjustment-detail' } },
      { path: ':module', canActivate: [moduleNavigationGuard], loadComponent: () => import('./shared/module-placeholder.component').then((m) => m.ModulePlaceholderComponent) },
    ],
  },
  { path: '**', redirectTo: 'dashboard' },
];
