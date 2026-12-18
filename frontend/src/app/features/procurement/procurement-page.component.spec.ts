import { TestBed } from '@angular/core/testing';
import { LOCALE_ID } from '@angular/core';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { ActionDialogs } from '../../shared/action-dialog';
import { AuthService } from '../../core/auth/auth.service';
import { SupplierApiService } from '../suppliers/supplier-api.service';
import { WarehouseApiService } from '../warehouses/warehouse-api.service';
import { ProcurementApiService, PurchaseOrder } from './procurement-api.service';
import { ProcurementPageComponent } from './procurement-page.component';

describe('ProcurementPageComponent goods receipt selection', () => {
  const order = (id: string, status: string, outstanding: string): PurchaseOrder => ({
    id, orderNumber: `PO-${id}`, supplierId: 'supplier-1', supplierName: 'Northwind Supply',
    warehouseId: 'warehouse-1', status, expectedDeliveryDate: '2026-12-20', currency: 'INR',
    netTotal: null, taxTotal: null, orderTotal: null, createdBy: 'employee-1', reviewerId: null,
    reason: 'Stock replenishment', decisionReason: null, cancelReason: null,
    createdAt: '2026-12-01T10:00:00Z', submittedAt: null, decidedAt: null, version: 1,
    lines: outstanding === '0' ? [] : [{
      id: `line-${id}`, productId: 'product-1', sku: 'SKU-1', productName: 'Widget',
      mappingId: 'mapping-1', supplierOfferId: 'offer-1', purchaseUnit: 'PCS', conversionFactor: '1',
      orderedQuantity: '5', fulfilledQuantity: '0', outstandingQuantity: outstanding,
      quotedUnitPrice: null, priceBasis: null, discountPercent: '0', gstRate: null,
      netAmount: null, taxAmount: null, lineTotal: null,
    }],
  });

  it('uses only assigned warehouses and skips the protected supplier lookup for an auditor', () => {
    const supplierLookup = vi.fn();
    const purchaseOrders = vi.fn(() => of({ content: [], page: 0, size: 25, totalElements: 0, totalPages: 0 }));
    const assigned = [
      { id: 'warehouse-1', warehouseCode: 'HYD', name: 'Hyderabad', allowNewProcurement: true },
      { id: 'warehouse-2', warehouseCode: 'BLR', name: 'Bengaluru', allowNewProcurement: true },
    ];
    TestBed.configureTestingModule({ providers: [
      provideRouter([]),
      { provide: ActivatedRoute, useValue: { snapshot: { routeConfig: { path: 'purchase-orders' }, paramMap: { get: () => null }, queryParamMap: { get: () => null } } } },
      { provide: AuthService, useValue: { currentEmployee: () => ({ id: 'auditor', roles: [{ role: 'AUDITOR', warehouseId: 'warehouse-1' }, { role: 'AUDITOR', warehouseId: 'warehouse-2' }], globalCapabilities: [] }) } },
      { provide: SupplierApiService, useValue: { list: supplierLookup } },
      { provide: WarehouseApiService, useValue: { listAll: () => of(assigned) } },
      { provide: ProcurementApiService, useValue: { purchaseOrders } },
    ] });
    const fixture = TestBed.createComponent(ProcurementPageComponent);
    fixture.detectChanges();
    expect(supplierLookup).not.toHaveBeenCalled();
    expect(purchaseOrders).toHaveBeenCalledWith(expect.objectContaining({ warehouseId: 'warehouse-1' }));
    const warehouse = fixture.nativeElement.querySelector('select') as HTMLSelectElement;
    expect(Array.from(warehouse.options).map(option => option.textContent?.trim()))
      .toEqual(['HYD · Hyderabad', 'BLR · Bengaluru']);
    expect(fixture.nativeElement.textContent).not.toContain('All suppliers');
  });

  it.each([true, false])('renders six distinct API rows with purchase cost access %s', (costs) => {
    const states = ['DRAFT','PENDING_APPROVAL','REJECTED','APPROVED','PARTIALLY_RECEIVED','RECEIVED'];
    const content = states.map((status, index) => ({
      ...order(String(index), status, '5'), orderTotal: costs ? 12345.67 : undefined,
    }));
    TestBed.configureTestingModule({ providers: [
      provideRouter([]),
      { provide: ActivatedRoute, useValue: { snapshot: { routeConfig: { path: 'purchase-orders' }, paramMap: { get: () => null }, queryParamMap: { get: () => null } } } },
      { provide: AuthService, useValue: { currentEmployee: () => ({
        roles: [{role: costs ? 'PROCUREMENT_MANAGER' : 'WAREHOUSE_STAFF', warehouseId: costs ? null : 'warehouse-1'}],
        globalCapabilities: costs ? ['PURCHASE_COST_READ','PURCHASE_COST_MANAGE'] : [],
      }) } },
      { provide: SupplierApiService, useValue: { list: () => of({content: []}) } },
      { provide: WarehouseApiService, useValue: { listAll: () => of([]) } },
      { provide: ProcurementApiService, useValue: { purchaseOrders: () => of({content, page: 0, size: 25, totalElements: 6, totalPages: 1}) } },
    ] });
    const fixture = TestBed.createComponent(ProcurementPageComponent);
    fixture.detectChanges();
    const rows = fixture.nativeElement.querySelectorAll('tbody tr');
    expect(rows).toHaveLength(6);
    expect(rows[1].querySelector('.badge').textContent.trim()).toBe('Pending approval');
    expect(rows[4].querySelector('.badge').textContent.trim()).toBe('Partially received');
    states.forEach((status, index) => {
      expect(rows[index].textContent).toContain('PO-' + index);
      expect(rows[index].querySelector('.badge').dataset.status).toBe(status);
      expect(rows[index].querySelectorAll('.number .currency-code')).toHaveLength(costs ? 1 : 0);
      expect(rows[index].querySelector('.number').textContent.trim()).toBe(costs ? 'INR 12,345.67' : '—');
    });
  });

  it('offers only approved or partially received orders with outstanding quantities', async () => {
    const approved = [order('APPROVED', 'APPROVED', '5'), order('EMPTY', 'APPROVED', '0')];
    const partial = [order('PARTIAL', 'PARTIALLY_RECEIVED', '2')];
    const purchaseOrders = vi.fn(({ status }: { status?: string }) => of({
      content: status === 'APPROVED' ? approved : partial, page: 0, size: 100, totalElements: status === 'APPROVED' ? 2 : 1, totalPages: 1,
    }));

    await TestBed.configureTestingModule({
      imports: [ProcurementPageComponent],
      providers: [
        provideRouter([]),
        { provide: ActivatedRoute, useValue: { snapshot: { routeConfig: { path: 'goods-receipts/new' }, paramMap: { get: () => null }, queryParamMap: { get: () => null } } } },
        { provide: ActionDialogs, useValue: { discard: () => true, open: vi.fn() } },
        { provide: AuthService, useValue: { currentEmployee: () => ({ id: 'employee-1', roles: [{ role: 'PROCUREMENT_MANAGER', warehouseId: 'warehouse-1' }], globalCapabilities: [] }) } },
        { provide: SupplierApiService, useValue: {} },
        { provide: WarehouseApiService, useValue: { listAll: () => of([]) } },
        { provide: ProcurementApiService, useValue: { purchaseOrders } },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(ProcurementPageComponent);
    fixture.detectChanges();

    expect(purchaseOrders).toHaveBeenCalledTimes(2);
    expect(purchaseOrders.mock.calls.map(([query]) => query.status)).toEqual(['APPROVED', 'PARTIALLY_RECEIVED']);
    expect(fixture.nativeElement.textContent).toContain('PO-APPROVED');
    expect(fixture.nativeElement.textContent).toContain('PO-PARTIAL');
    expect(fixture.nativeElement.textContent).not.toContain('PO-EMPTY');
  });

  it('formats purchase-order totals and line totals with Indian INR grouping', async () => {
    const purchaseOrder = {
      ...order('VISIBLE', 'APPROVED', '5'),
      netTotal: '1200000.00', taxTotal: '34567.89', orderTotal: '1234567.89',
      lines: [{ ...order('VISIBLE', 'APPROVED', '5').lines[0], lineTotal: '123456.78' }],
    };
    await TestBed.configureTestingModule({
      imports: [ProcurementPageComponent],
      providers: [
        { provide: LOCALE_ID, useValue: 'en-IN' },
        provideRouter([]),
        { provide: ActivatedRoute, useValue: { snapshot: { routeConfig: { path: 'purchase-orders/:id' }, paramMap: { get: () => 'po-1' }, queryParamMap: { get: () => null } } } },
        { provide: ActionDialogs, useValue: { discard: () => true, open: vi.fn() } },
        { provide: AuthService, useValue: { currentEmployee: () => ({ id: 'employee-1', roles: [], globalCapabilities: ['PURCHASE_COST_READ'] }) } },
        { provide: SupplierApiService, useValue: {} },
        { provide: WarehouseApiService, useValue: { get: () => of({ id: 'warehouse-1', warehouseCode: 'WH-1', name: 'Pune DC' }) } },
        { provide: ProcurementApiService, useValue: { purchaseOrder: () => of(purchaseOrder) } },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(ProcurementPageComponent);
    fixture.detectChanges();
    const text = fixture.nativeElement.textContent;
    expect(text).toContain('INR 12,00,000.00');
    expect(text).toContain('INR 34,567.89');
    expect(text).toContain('INR 12,34,567.89');
    expect(text).toContain('INR 1,23,456.78');
    expect(fixture.componentInstance.formatMoney('9999999999999999.99', 'INR')).toBe('INR 9,99,99,99,99,99,99,999.99');
  });
});
