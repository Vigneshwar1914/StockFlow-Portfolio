import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { of, Subject, throwError } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import {
  StockOperationsApiService,
  isOpeningStock,
  StockRecord,
} from './stock-operations-api.service';
import { StockOperationsPageComponent } from './stock-operations-page.component';
import { WarehouseApiService } from '../warehouses/warehouse-api.service';
import { InventoryApiService } from '../inventory/inventory-api.service';

describe('Stock record display', () => {
  const common = {
    id: 'record',
    mappingId: 'mapping',
    warehouseId: 'warehouse',
    status: 'PENDING',
    unitCost: null,
    expectedBalanceVersion: 0,
    stockMovementId: null,
    makerId: 'maker',
    reviewerId: null,
    reason: 'Initial count',
    decisionReason: null,
    createdAt: '2026-01-01',
    decidedAt: null,
    version: 0,
  };

  it('recognizes opening quantities even with hidden cost', () => {
    const record: StockRecord = { ...common, quantity: '0.125', idempotencyKey: 'key' };
    expect(isOpeningStock(record)).toBe(true);
  });

  it('keeps net-zero bucket changes on the adjustment path', () => {
    const record: StockRecord = {
      ...common,
      sellableDelta: '-1',
      damagedDelta: '1',
      quarantinedDelta: '0',
    };
    expect(isOpeningStock(record)).toBe(false);
  });
});

describe('StockOperationsPageComponent', () => {
  it('loads opening stock for the first authorized warehouse without requiring a tab retry', () => {
    const warehouseApi = {
      listAll: () =>
        of([
          {
            id: 'warehouse-1',
            warehouseCode: 'WH-001',
            name: 'Primary',
            allowOutgoingTransfers: false,
            allowIncomingTransfers: false,
          },
        ]),
    };
    const operationsApi = {
      openingStock: vi.fn(() =>
        of({ content: [], page: 0, size: 25, totalElements: 0, totalPages: 0 }),
      ),
      adjustments: vi.fn(() =>
        of({ content: [], page: 0, size: 25, totalElements: 0, totalPages: 0 }),
      ),
    };
    TestBed.configureTestingModule({
      imports: [StockOperationsPageComponent],
      providers: [
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: {
              data: { mode: 'adjustments', title: 'Stock adjustments' },
              paramMap: { get: () => null },
              queryParamMap: { get: (key: string) => (key === 'status' ? 'PENDING' : null) },
            },
          },
        },
        { provide: WarehouseApiService, useValue: warehouseApi },
        { provide: StockOperationsApiService, useValue: operationsApi },
        {
          provide: AuthService,
          useValue: {
            currentEmployee: signal({
              id: 'employee-1',
              employeeCode: 'E-1',
              email: 'staff@example.test',
              firstName: 'Warehouse',
              lastName: 'Staff',
              roles: [{ role: 'WAREHOUSE_STAFF', warehouseId: 'warehouse-1' }],
              globalCapabilities: [],
            }),
          },
        },
      ],
    });

    const fixture = TestBed.createComponent(StockOperationsPageComponent);
    fixture.detectChanges();

    expect(operationsApi.adjustments).toHaveBeenCalledWith({
      warehouseId: 'warehouse-1',
      status: 'PENDING',
      page: 0,
      size: 25,
    });
    const statusSelect = fixture.nativeElement.querySelector(
      '.filters label:nth-of-type(2) select',
    ) as HTMLSelectElement;
    expect([...statusSelect.options].map((option) => option.value)).toEqual([
      '',
      'PENDING',
      'APPROVED',
      'REJECTED',
    ]);
    expect(statusSelect.options[1].textContent).toBe('Pending approval');
    expect(statusSelect.value).toBe('PENDING');
    statusSelect.value = 'PENDING';
    statusSelect.dispatchEvent(new Event('change'));
    expect(operationsApi.adjustments).toHaveBeenLastCalledWith({
      warehouseId: 'warehouse-1',
      status: 'PENDING',
      page: 0,
      size: 25,
    });
    const openingTab = [...fixture.nativeElement.querySelectorAll('button')].find(
      (button: HTMLButtonElement) => button.textContent?.includes('Opening stock'),
    ) as HTMLButtonElement;
    openingTab.click();
    expect(fixture.componentInstance.title).toBe('Opening stock');
    expect(
      [...fixture.nativeElement.querySelectorAll('a')].some((link: HTMLAnchorElement) =>
        link.textContent?.includes('New opening stock request'),
      ),
    ).toBe(false);
    expect(operationsApi.openingStock).toHaveBeenCalledWith({
      warehouseId: 'warehouse-1',
      status: 'PENDING',
      page: 0,
      size: 25,
    });
    fixture.destroy();
  });

  it('defaults a global user to an active warehouse, preserves later selection, and changes the Opening Stock context', () => {
    const warehouses = [
      {
        id: 'warehouse-1',
        name: 'Pune Centre',
        lifecycleStatus: 'ACTIVE',
        allowOutgoingTransfers: true,
        allowIncomingTransfers: true,
      },
      {
        id: 'warehouse-2',
        name: 'Hyderabad Distribution Centre',
        lifecycleStatus: 'ACTIVE',
        allowOutgoingTransfers: true,
        allowIncomingTransfers: true,
      },
    ];
    const operationsApi = {
      adjustments: vi.fn(() =>
        of({ content: [], page: 0, size: 25, totalElements: 0, totalPages: 0 }),
      ),
      openingStock: vi.fn(() =>
        of({
          content: [
            {
              id: '12345678-90ab-cdef-1234-567890abcdef',
              mappingId: 'mapping-1',
              status: 'PENDING',
              quantity: '12345.500',
              reason: 'initial stock',
              createdAt: '2026-12-08T00:00:00Z',
            },
          ],
          page: 0,
          size: 25,
          totalElements: 1,
          totalPages: 1,
        }),
      ),
    };
    TestBed.configureTestingModule({
      imports: [StockOperationsPageComponent],
      providers: [
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: {
              data: { mode: 'adjustments', title: 'Stock adjustments' },
              paramMap: { get: () => null },
              queryParamMap: { get: () => null },
            },
          },
        },
        { provide: WarehouseApiService, useValue: { listAll: () => of(warehouses) } },
        { provide: StockOperationsApiService, useValue: operationsApi },
        {
          provide: InventoryApiService,
          useValue: {
            mapping: vi.fn(() => of({ id: 'mapping-1', productId: 'product-1' })),
            product: vi.fn(() =>
              of({ id: 'product-1', sku: 'SKU-1', name: 'Demo product', baseUnitCode: 'EA' }),
            ),
          },
        },
        {
          provide: AuthService,
          useValue: {
            currentEmployee: signal({
              id: 'admin',
              employeeCode: 'E-ADMIN',
              email: 'admin@example.test',
              firstName: 'Admin',
              lastName: null,
              roles: [{ role: 'SUPER_ADMIN', warehouseId: null }],
              globalCapabilities: [],
            }),
          },
        },
      ],
    });
    const fixture = TestBed.createComponent(StockOperationsPageComponent);
    fixture.detectChanges();
    expect(operationsApi.adjustments).toHaveBeenCalledWith({
      warehouseId: 'warehouse-1',
      status: '',
      page: 0,
      size: 25,
    });
    const openingTab = [...fixture.nativeElement.querySelectorAll('button')].find(
      (button: HTMLButtonElement) => button.textContent?.includes('Opening stock'),
    ) as HTMLButtonElement;
    fixture.componentInstance.selectWarehouse('warehouse-2');
    openingTab.click();
    fixture.detectChanges();
    expect(fixture.componentInstance.title).toBe('Opening stock');
    expect(fixture.nativeElement.textContent).toContain('New opening stock request');
    expect(fixture.nativeElement.textContent).toContain('Record 12345678');
    expect(fixture.nativeElement.textContent).toContain('Demo product · SKU-1');
    expect(fixture.nativeElement.textContent).toContain('12,345.5 EA');
    const recordLink = [...fixture.nativeElement.querySelectorAll('a')].find(
      (link: HTMLAnchorElement) => link.textContent?.includes('Record 12345678'),
    ) as HTMLAnchorElement;
    expect(recordLink.title).toBe('12345678-90ab-cdef-1234-567890abcdef');
    expect(fixture.componentInstance.statusLabel('PENDING_APPROVAL')).toBe('Pending approval');
    expect(fixture.componentInstance.quantity('12345.001200')).toBe('12,345.0012');
    expect(operationsApi.openingStock).toHaveBeenCalledWith({
      warehouseId: 'warehouse-2',
      status: '',
      page: 0,
      size: 25,
    });
  });

  it('resolves opening stock detail product, quantity, unit, and status without showing UUIDs', async () => {
    const product = new Subject<object>();
    TestBed.configureTestingModule({
      imports: [StockOperationsPageComponent],
      providers: [
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: {
              data: { mode: 'adjustment-detail', title: 'Adjustment details' },
              paramMap: { get: () => 'entry-1' },
              queryParamMap: { get: () => null },
            },
          },
        },
        { provide: WarehouseApiService, useValue: { listAll: () => of([]) } },
        {
          provide: StockOperationsApiService,
          useValue: {
            adjustment: () => throwError(() => ({ status: 404 })),
            openingStockEntry: () =>
              of({
                id: 'entry-1',
                mappingId: 'mapping-1',
                warehouseId: 'warehouse-1',
                status: 'PENDING',
                quantity: '1250.000',
                unitCost: '42.00',
                makerId: 'maker-1',
                stockMovementId: null,
                reason: 'opening balance',
                version: 1,
              }),
          },
        },
        {
          provide: InventoryApiService,
          useValue: {
            mapping: () => of({ id: 'mapping-1', productId: 'product-1' }),
            product: () => product,
          },
        },
        {
          provide: AuthService,
          useValue: {
            currentEmployee: signal({
              id: 'admin',
              roles: [{ role: 'SUPER_ADMIN', warehouseId: null }],
              globalCapabilities: [],
            }),
          },
        },
      ],
    });
    const fixture = TestBed.createComponent(StockOperationsPageComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    product.next({ id: 'product-1', sku: 'SKU-1', name: 'Demo product', baseUnitCode: 'EA' });
    product.complete();
    await fixture.whenStable();

    expect(fixture.nativeElement.textContent).toContain('Demo product · SKU-1');
    expect(fixture.nativeElement.querySelector('h1').textContent).toBe('Opening stock details');
    expect(fixture.nativeElement.textContent).toContain('Opening quantity 1,250 EA');
    expect(fixture.nativeElement.textContent).toContain('Pending');
    expect(fixture.nativeElement.textContent).not.toContain('Product 12345678');
  });

  it('retries a failed mapping on the detail page after the list is gone', async () => {
    const mapping = vi
      .fn()
      .mockReturnValueOnce(throwError(() => ({ status: 503 })))
      .mockReturnValueOnce(of({ id: 'm', productId: 'p' }));
    TestBed.configureTestingModule({
      imports: [StockOperationsPageComponent],
      providers: [
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { data: { mode: 'adjustment-detail' }, paramMap: { get: () => 'entry' } },
          },
        },
        { provide: WarehouseApiService, useValue: { listAll: () => of([]) } },
        {
          provide: StockOperationsApiService,
          useValue: {
            adjustment: () =>
              of({
                id: 'entry',
                mappingId: 'm',
                warehouseId: 'w',
                status: 'PENDING',
                sellableDelta: '1',
                damagedDelta: '0',
                quarantinedDelta: '0',
              }),
          },
        },
        {
          provide: InventoryApiService,
          useValue: {
            mapping,
            product: () => of({ id: 'p', sku: 'CB-100', name: 'Cable', baseUnitCode: 'M' }),
          },
        },
        { provide: AuthService, useValue: { currentEmployee: signal(null) } },
      ],
    });
    const fixture = TestBed.createComponent(StockOperationsPageComponent);
    await fixture.whenStable();
    expect(fixture.nativeElement.textContent).toContain('Product mapping lookup failed');
    fixture.componentInstance.retryFailedProductLookups();
    await fixture.whenStable();
    expect(fixture.nativeElement.textContent).toContain('Cable · CB-100');
    expect(mapping).toHaveBeenCalledTimes(2);
  });

  it('starts product lookup from a direct transfer detail route', async () => {
    const product = vi.fn(() => of({ id: 'p', name: 'Cable', sku: 'CB-100', baseUnitCode: 'M' }));
    TestBed.configureTestingModule({
      imports: [StockOperationsPageComponent],
      providers: [
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { data: { mode: 'transfer-detail' }, paramMap: { get: () => 'transfer-id' } },
          },
        },
        { provide: WarehouseApiService, useValue: { listAll: () => of([]) } },
        {
          provide: StockOperationsApiService,
          useValue: {
            transfer: () =>
              of({
                id: 'transfer-id',
                transferNumber: 'TR-100',
                status: 'DRAFT',
                lines: [
                  {
                    id: 'line-1',
                    productId: 'p',
                    requestedQuantity: '1.5',
                    dispatchedQuantity: '0',
                    receivedQuantity: '0',
                    cancelledQuantity: '0',
                  },
                ],
              }),
          },
        },
        { provide: InventoryApiService, useValue: { product } },
        { provide: AuthService, useValue: { currentEmployee: signal(null) } },
      ],
    });
    const fixture = TestBed.createComponent(StockOperationsPageComponent);
    await fixture.whenStable();
    expect(product).toHaveBeenCalledExactlyOnceWith('p');
    expect(fixture.nativeElement.textContent).toContain('Cable · CB-100');
    expect(fixture.nativeElement.textContent).toContain('1.5 M');
  });

  it('distinguishes failed product states and net-zero bucket reclassification', () => {
    TestBed.configureTestingModule({
      imports: [StockOperationsPageComponent],
      providers: [
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: {
              data: { mode: 'adjustment-detail', title: 'Adjustment details' },
              paramMap: { get: () => null },
              queryParamMap: { get: () => null },
            },
          },
        },
        { provide: WarehouseApiService, useValue: { listAll: () => of([]) } },
        { provide: StockOperationsApiService, useValue: {} },
        { provide: AuthService, useValue: { currentEmployee: signal(null) } },
      ],
    });
    const fixture = TestBed.createComponent(StockOperationsPageComponent);
    const component = fixture.componentInstance;
    component.productLookupStatus.set('p-missing', 'missing');
    component.productLookupStatus.set('p-restricted', 'restricted');
    component.productLookupStatus.set('p-failed', 'request-failed');
    expect(component.productName('p-missing')).toBe('Product record not found');
    expect(component.productName('p-restricted')).toBe('Product access restricted');
    expect(component.productName('p-failed')).toContain('retry');
    expect(
      component.adjustmentQuantity({
        sellableDelta: '1',
        damagedDelta: '-1',
        quarantinedDelta: '0',
      } as any),
    ).toContain('bucket reclassification');
    fixture.destroy();
  });
});
