import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { DashboardApiService } from './dashboard-api.service';
import { dashboardWarehouseScope } from './dashboard.models';

describe('DashboardApiService', () => {
  let api: DashboardApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    api = TestBed.inject(DashboardApiService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('loads actual dashboard aggregates and paginated alerts from the backend', async () => {
    const dashboardResult = new Promise((resolve) => api.dashboard().subscribe(resolve));
    const dashboard = http.expectOne('/api/dashboard');
    dashboard.flush({ activeProducts: 4, inventoryValuation: '120.00', lowStockProducts: 1 });
    expect(await dashboardResult).toMatchObject({ activeProducts: 4, inventoryValuation: '120.00' });

    const alertsResult = new Promise((resolve) => api.alerts(0, 5).subscribe(resolve));
    const alerts = http.expectOne('/api/alerts?page=0&size=5');
    alerts.flush({ content: [], page: 0, size: 5, totalElements: 0, totalPages: 0 });
    expect(await alertsResult).toMatchObject({ totalElements: 0, content: [] });
  });

  it('adds warehouse scope for assigned users while leaving global admins unfiltered', async () => {
    const dashboardResult = new Promise((resolve) => api.dashboard('warehouse-1').subscribe(resolve));
    http.expectOne('/api/dashboard?warehouseId=warehouse-1').flush({ activeProducts: 0 });
    await dashboardResult;

    const alertsResult = new Promise((resolve) => api.alerts(0, 6, 'warehouse-1').subscribe(resolve));
    http.expectOne('/api/alerts?page=0&size=6&warehouseId=warehouse-1').flush({ content: [], page: 0, size: 6, totalElements: 0, totalPages: 0 });
    await alertsResult;

    expect(dashboardWarehouseScope({
      id: 'employee-1', employeeCode: 'E-1', email: 'warehouse@example.test', firstName: 'Warehouse', lastName: null,
      roles: [{ role: 'INVENTORY_MANAGER', warehouseId: 'warehouse-1' }],
    })).toEqual({ kind: 'warehouses', warehouseIds: ['warehouse-1'] });
    expect(dashboardWarehouseScope({
      id: 'admin-1', employeeCode: 'A-1', email: 'admin@example.test', firstName: 'Admin', lastName: null,
      roles: [{ role: 'SUPER_ADMIN', warehouseId: null }],
    })).toEqual({ kind: 'organization' });
  });
});
