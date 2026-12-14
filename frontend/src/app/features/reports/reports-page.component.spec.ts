import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { AuthService } from '../../core/auth/auth.service';
import { ReportsPageComponent } from './reports-page.component';

describe('ReportsPageComponent', () => {
  it('hides financial reports without the required report capabilities', () => {
    TestBed.configureTestingModule({
      imports: [ReportsPageComponent],
      providers: [provideHttpClient(), provideHttpClientTesting(), {
        provide: AuthService,
        useValue: { currentEmployee: signal({
          id: 'employee-1', employeeCode: 'E-1', email: 'staff@example.test', firstName: 'Warehouse', lastName: 'Staff',
          roles: [{ role: 'WAREHOUSE_STAFF', warehouseId: 'warehouse-1' }], globalCapabilities: [],
        }) },
      }],
    });
    const fixture = TestBed.createComponent(ReportsPageComponent);
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Inventory Stock Report');
    expect(fixture.nativeElement.textContent).not.toContain('Inventory Valuation Report');
    expect(fixture.nativeElement.textContent).not.toContain('Purchase Report');
    expect(fixture.nativeElement.textContent).not.toContain('Sales Report');
  });

  it('renders a successful preview from the first Preview click when the response arrives', () => {
    TestBed.configureTestingModule({
      imports: [ReportsPageComponent],
      providers: [provideHttpClient(), provideHttpClientTesting(), {
        provide: AuthService,
        useValue: { currentEmployee: signal({
          id: 'employee-1', employeeCode: 'E-1', email: 'staff@example.test', firstName: 'Warehouse', lastName: 'Staff',
          roles: [{ role: 'WAREHOUSE_STAFF', warehouseId: 'warehouse-1' }], globalCapabilities: [],
        }) },
      }],
    });
    const fixture = TestBed.createComponent(ReportsPageComponent);
    fixture.detectChanges();
    fixture.nativeElement.querySelector('button.primary').click();
    fixture.detectChanges();
    const picker = fixture.nativeElement.querySelector('input[role="combobox"]') as HTMLInputElement;
    picker.focus(); fixture.detectChanges();
    expect(picker.getAttribute('aria-expanded')).toBe('false');
    picker.click(); fixture.detectChanges();
    expect(picker.getAttribute('aria-expanded')).toBe('true');
    document.body.click(); fixture.detectChanges();
    expect(picker.getAttribute('aria-expanded')).toBe('false');
    fixture.nativeElement.querySelector('button.primary').click();

    const http = TestBed.inject(HttpTestingController);
    http.expectOne((candidate) => candidate.url === '/api/warehouses').flush({ content: [{ id: 'warehouse-1', warehouseCode: 'WH-001', name: 'Pune Distribution Centre' }], page: 0, size: 100, totalElements: 1 });
    http.expectOne((candidate) => candidate.url === '/api/products').flush({ items: [{ id: 'product-1', sku: 'SKU-1', name: 'Stock Item', categoryId: null, baseUnitCode: 'EA', description: null, brand: null, manufacturer: null, modelNumber: null, status: 'ACTIVE', createdAt: '', updatedAt: '', version: 1 }], page: 0, size: 25, total: 1 });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Pune Distribution Centre');
    expect(fixture.nativeElement.textContent).toContain('Type to search active products.');
    expect(fixture.nativeElement.textContent).not.toContain('Optional backend status');
    const request = http.expectOne((candidate) => candidate.url === '/api/reports/inventory-stock');
    expect(request.request.params.get('warehouseId')).toBe('warehouse-1');
    expect(request.request.params.get('page')).toBe('0');
    expect(request.request.params.get('size')).toBe('25');
    request.flush({
      report: 'inventory-stock', headers: ['sku'], content: [{ sku: 'DEMO-120' }],
      page: 0, size: 25, totalElements: 120, totalPages: 5,
    });
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('DEMO-120');
    expect(fixture.nativeElement.textContent).toContain('120 matching records');
    expect(fixture.nativeElement.textContent).toContain('Showing 1–25 of 120 records');
    http.verify();
  });

  it('humanizes report headers and formats exact quantity decimals without altering precision', () => {
    TestBed.configureTestingModule({ imports: [ReportsPageComponent], providers: [provideHttpClient(), provideHttpClientTesting(), { provide: AuthService, useValue: { currentEmployee: signal(null) } }] });
    const fixture = TestBed.createComponent(ReportsPageComponent);
    expect(fixture.componentInstance.columnLabel('sellable_quantity')).toBe('Sellable quantity');
    expect(fixture.componentInstance.columnLabel('product_name')).toBe('Product');
    expect(fixture.componentInstance.displayValue('sellable_quantity', '1234567.000125')).toBe('12,34,567.000125');
    expect(fixture.componentInstance.displayValue('status', 'PENDING_APPROVAL')).toBe('Pending approval');
    expect(fixture.componentInstance.displayValue('unit_cost', '1.250100')).toBe('INR 1.2501');
    expect(fixture.componentInstance.displayValue('carrying_value_delta', -250330)).toBe('INR -2,50,330.00');
    expect(fixture.componentInstance.displayValue('order_total', null)).toBe('—');
    expect(fixture.componentInstance.displayValue('sku', '001.000')).toBe('001.000');
    expect(fixture.componentInstance.isIdentifier('product_id')).toBe(true);
  });

  it('loads searchable report product options page by page', () => {
    TestBed.configureTestingModule({
      imports: [ReportsPageComponent],
      providers: [provideHttpClient(), provideHttpClientTesting(), {
        provide: AuthService,
        useValue: { currentEmployee: signal({ roles: [{ role: 'SUPER_ADMIN', warehouseId: null }], globalCapabilities: [] }) },
      }],
    });
    const fixture = TestBed.createComponent(ReportsPageComponent);
    const http = TestBed.inject(HttpTestingController);
    fixture.componentInstance.open(fixture.componentInstance.reports()[0]);
    http.expectOne('/api/warehouses?lifecycleStatus=ACTIVE&page=0&size=100').flush({ content: [], page: 0, size: 100, totalElements: 0 });
    const firstPage = http.expectOne(request => request.url === '/api/products' && request.params.get('page') === '0');
    const product = (id: string) => ({ id, sku: `SKU-${id}`, name: `Product ${id}`, categoryId: null, baseUnitCode: 'EA', description: null, brand: null, manufacturer: null, modelNumber: null, status: 'ACTIVE', createdAt: '', updatedAt: '', version: 1 });
    firstPage.flush({ items: Array.from({ length: 25 }, (_, index) => product(String(index + 1))), page: 0, size: 25, total: 26 });
    fixture.detectChanges();
    expect(fixture.componentInstance.productOptions()).toHaveLength(25);
    fixture.componentInstance.loadMoreProducts();
    const secondPage = http.expectOne(request => request.url === '/api/products' && request.params.get('page') === '1');
    secondPage.flush({ items: [product('26')], page: 1, size: 25, total: 26 });
    expect(fixture.componentInstance.productOptions()).toHaveLength(26);
    http.verify();
  });

  it('uses a keyboard-operable searchable product picker and report-specific status choices', () => {
    TestBed.configureTestingModule({ imports: [ReportsPageComponent], providers: [provideHttpClient(), provideHttpClientTesting(), { provide: AuthService, useValue: { currentEmployee: signal({ roles: [{ role: 'SUPER_ADMIN', warehouseId: null }], globalCapabilities: [] }) } }] });
    const fixture = TestBed.createComponent(ReportsPageComponent); const component = fixture.componentInstance;
    component.selected.set(component.reports().find(report => report.id === 'sales')!);
    component.productOptions.set([{ id: 'p1', sku: 'SKU-1', name: 'Stock Item', categoryId: null, baseUnitCode: 'PCS', description: null, brand: null, manufacturer: null, modelNumber: null, status: 'ACTIVE', createdAt: '', updatedAt: '', version: 1 }]);
    component.productListOpen.set(true); component.productPickerKey(new KeyboardEvent('keydown', { key: 'ArrowDown' })); component.productPickerKey(new KeyboardEvent('keydown', { key: 'Enter' }));
    expect(component.productId()).toBe('p1'); expect(component.productSearch()).toBe('Stock Item · SKU-1'); expect(component.productListOpen()).toBe(false);
    expect(component.statusChoices()).toContain('AWAITING_PAYMENT'); expect(component.statusChoices()).not.toContain('IN_TRANSIT');
    fixture.detectChanges(); expect(fixture.nativeElement.textContent).toContain('Product');
  });
});
