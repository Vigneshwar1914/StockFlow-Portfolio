import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import { AuthService } from '../../core/auth/auth.service';
import { AlertsPageComponent } from './alerts-page.component';

describe('AlertsPageComponent', () => {
  it('loads alerts using the assigned warehouse scope for non-global employees', () => {
    TestBed.configureTestingModule({
      imports: [AlertsPageComponent],
      providers: [provideHttpClient(), provideHttpClientTesting(), {
        provide: AuthService,
        useValue: { currentEmployee: signal({
          id: 'employee-1', employeeCode: 'E-1', email: 'staff@example.test', firstName: 'Warehouse', lastName: 'Staff',
          roles: [{ role: 'WAREHOUSE_STAFF', warehouseId: 'af3a6e50-12f3-4eaf-9bad-2f5a3ab72821' }],
        }) },
      }],
    });
    const fixture = TestBed.createComponent(AlertsPageComponent);
    const http = TestBed.inject(HttpTestingController);
    http.expectOne('/api/warehouses?page=0&size=100').flush({ content: [{ id: 'af3a6e50-12f3-4eaf-9bad-2f5a3ab72821', warehouseCode: 'WH-0042', name: 'Hyderabad Distribution Centre' }], page: 0, size: 100, totalElements: 1 });
    const request = http.expectOne('/api/alerts?page=0&size=25&warehouseId=af3a6e50-12f3-4eaf-9bad-2f5a3ab72821');
    request.flush({ content: [{ type: 'LOW_STOCK', resourceId: 'mapping-1', warehouseId: 'af3a6e50-12f3-4eaf-9bad-2f5a3ab72821', title: 'Demo item is below its low-stock threshold', detail: '42.500', occurredAt: '2026-12-08T00:00:00Z' }], page: 0, size: 25, totalElements: 1, totalPages: 1 });
    http.expectOne('/api/product-warehouse-mappings/mapping-1').flush({ id: 'mapping-1', productId: 'product-1' });
    http.expectOne('/api/products/product-1').flush({ id: 'product-1', sku: 'DEMO-1', name: 'Demo item', baseUnitCode: 'EA' });
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('active alerts in scope');
    expect(fixture.nativeElement.textContent).toContain('Hyderabad Distribution Centre');
    expect(fixture.nativeElement.textContent).toContain('42.5 EA');
    expect(fixture.componentInstance.warehouseLabel('af3a6e50-12f3-4eaf-9bad-2f5a3ab72821')).toBe('WH-0042 · Hyderabad Distribution Centre');
    expect(fixture.componentInstance.typeLabel('PENDING_TRANSFER')).toBe('Pending transfer');
    expect(fixture.componentInstance.alertDetail({ type: 'LOW_STOCK', resourceId: 'mapping-1', detail: '0.000000' } as any)).toBe('0 EA');
    http.verify();
  });
});
