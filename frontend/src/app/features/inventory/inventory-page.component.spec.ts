import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';
import { InventoryPageComponent } from './inventory-page.component';

function setup(mode: 'list' | 'movements' = 'list', scoped = false) {
  TestBed.configureTestingModule({
    imports: [InventoryPageComponent],
    providers: [
      provideRouter([]),
      { provide: ActivatedRoute, useValue: { snapshot: {
        paramMap: { get: () => null },
        queryParamMap: { get: () => null },
        routeConfig: { path: mode === 'movements' ?'inventory/movements' : 'inventory' },
      } } },
      provideHttpClient(),
      provideHttpClientTesting(),
      { provide: AuthService, useValue: { currentEmployee: () => ({ roles: scoped ? ['hyd', 'blr'].map(warehouseId => ({ role: 'AUDITOR', warehouseId })) : [{ role: 'SUPER_ADMIN', warehouseId: null }], globalCapabilities: [] }) } },
    ],
  });
  const http = TestBed.inject(HttpTestingController);
  const fixture = TestBed.createComponent(InventoryPageComponent);
  fixture.detectChanges();
  return { http, fixture };
}

function balance(mappingId: string, productId: string, productName: string, productSku: string, baseUnitCode: string, carryingValue?: string) {
  return {
    mappingId, productId, warehouseId: 'wh-1', mappingStatus: 'ACTIVE',
    productName, productSku, baseUnitCode,
    sellableQuantity: '2.500006', damagedQuantity: '0', quarantinedQuantity: '0',
    physicalQuantity: '2.500006', availableQuantity: '2.500006',
    availabilityBasis: 'SELLABLE_MINUS_ACTIVE_RESERVATIONS', valuationStatus: carryingValue === undefined ?'UNVALUED' : 'VALUED',
    ...(carryingValue === undefined ?{} : { carryingValue }), balanceVersion: 1,
  };
}

function flushWarehouses(http: HttpTestingController, ids = ['wh-1']) {
  http.expectOne(request => request.url === '/api/warehouses').flush({
    content: ids.map((id, index) => ({ id, warehouseCode: `WH-${index + 1}`, name: `Warehouse ${index + 1}`, type: 'DISTRIBUTION_CENTER' })),
    page: 0, size: 100, totalElements: ids.length,
  });
}

function flushBalances(http: HttpTestingController, rows: unknown[], page = 0, totalPages = 1) {
  http.expectOne(request => request.url === '/api/inventory/balances' && request.params.get('page') === String(page))
    .flush(JSON.stringify({ content: rows, page, size: 25, totalElements: rows.length, totalPages }));
}

describe('InventoryPageComponent', () => {
  it('switches assigned warehouses without retaining the previous stock', async () => {
    const { http, fixture } = setup('list', true);
    flushWarehouses(http, ['blr', 'hyd']);
    for (const [id, qty] of [['hyd', '58'], ['blr', '29'], ['hyd', '58']]) {
      await fixture.whenStable();
      const select: HTMLSelectElement = fixture.nativeElement.querySelector('select');
      if (fixture.componentInstance.selected() !== id) {
        select.value = id;
        select.dispatchEvent(new Event('change'));
        fixture.detectChanges();
      }
      expect(select.value).toBe(id);
      const request = http.expectOne(r => r.url === '/api/inventory/balances');
      expect(request.request.params.get('warehouseId')).toBe(id);
      expect(fixture.componentInstance.page()).toBeNull();
      const row = { ...balance(id, 'p', 'Cable', 'SKU', 'PCS'), warehouseId: id,
        sellableQuantity: qty, physicalQuantity: qty, availableQuantity: qty };
      request.flush(JSON.stringify({ content: [row], page: 0, size: 25, totalElements: 1, totalPages: 1 }));
      await fixture.whenStable();
      expect(fixture.nativeElement.querySelector('tbody').textContent).toContain(qty + ' PCS');
    }
    http.verify();
  });
  it('cancels obsolete loads and rejects rows from another warehouse', async () => {
    const { http, fixture } = setup('list', true);
    flushWarehouses(http, ['hyd', 'blr']);
    const first = http.expectOne(r => r.params.get('warehouseId') === 'hyd');
    fixture.componentInstance.selectWarehouse('blr');
    expect(first.cancelled).toBe(true);
    flushBalances(http, [balance('a', 'p', 'Wrong warehouse', 'sku', 'PCS')]);
    await fixture.whenStable();
    expect(fixture.nativeElement.textContent).not.toContain('Wrong warehouse');
    expect(fixture.nativeElement.textContent).toContain('did not match');
    http.verify();
  });

  it('renders server-enriched product labels and units without product requests and preserves exact authorized valuation', async () => {
    const { http, fixture } = setup();
    flushWarehouses(http);
    flushBalances(http, [balance('map-1', 'product-1', 'Demo product', 'SKU-1', 'EA', '1234567.123456')]);
    await fixture.whenStable();

    const content = fixture.nativeElement.textContent as string;
    expect(content).toContain('Demo product · SKU-1');
    expect(content).toContain('Warehouse 1');
    expect(content).toContain('2.500006 EA');
    expect(content).toContain('INR 12,34,567.12');
    expect(content).not.toContain('Loading product');
    expect(http.match(request => request.url.startsWith('/api/products/'))).toHaveLength(0);

    fixture.nativeElement.querySelector('.refresh').click();
    http.expectOne(request => request.url === '/api/inventory/balances').flush('{"content":[],"page":0,"size":25,"totalElements":0,"totalPages":0}');
    http.verify();
  });

  it('renders every row when omitted and null currency values arrive, and formats zero and malformed inputs safely', async () => {
    const { http, fixture } = setup();
    flushWarehouses(http);
    flushBalances(http, [
      balance('map-1', 'product-1', 'First product', 'SKU-1', 'EA'),
      balance('map-3', 'product-1', 'First product', 'SKU-1', 'EA'),
      { ...balance('map-2', 'product-2', 'Second product', 'SKU-2', 'PCS'), carryingValue: null },
    ]);
    await fixture.whenStable();

    const content = fixture.nativeElement.textContent as string;
    expect(content).toContain('First product · SKU-1');
    expect(content).toContain('Second product · SKU-2');
    expect(content).toContain('2.500006 PCS');
    expect(content.match(/unvalued/gi)?.length).toBeGreaterThanOrEqual(2);
    expect(content).not.toContain('Loading product');
    expect(http.match(request => request.url.startsWith('/api/products/'))).toHaveLength(0);

    const formatInr = fixture.componentInstance.formatInr.bind(fixture.componentInstance);
    expect(formatInr(undefined as never)).toBe('Cost unavailable');
    expect(formatInr(null as never)).toBe('Cost unavailable');
    expect(formatInr(0 as never)).toBe('INR 0.00');
    expect(formatInr('0')).toBe('INR 0.00');
    expect(formatInr(1234.5 as never)).toBe('INR 1,234.50');
    expect(formatInr('not-a-value')).toBe('Cost unavailable');
    http.verify();
  });

  it('replaces enriched rows on pagination and warehouse switching without follow-up requests', async () => {
    const { http, fixture } = setup();
    flushWarehouses(http, ['wh-1', 'wh-2']);
    flushBalances(http, [balance('map-1', 'product-1', 'First page product', 'SKU-1', 'EA')], 0, 2);
    await fixture.whenStable();

    fixture.componentInstance.changePage(1);
    flushBalances(http, [balance('map-2', 'product-2', 'Second page product', 'SKU-2', 'BOX')], 1, 2);
    await fixture.whenStable();
    expect(fixture.nativeElement.textContent).toContain('Second page product · SKU-2');
    expect(fixture.nativeElement.textContent).not.toContain('First page product');
    expect(fixture.nativeElement.textContent).toContain('2.500006 BOX');

    fixture.componentInstance.selectWarehouse('wh-2');
    http.expectOne(request => request.url === '/api/inventory/balances' && request.params.get('warehouseId') === 'wh-2' && request.params.get('page') === '0')
      .flush(JSON.stringify({ content: [{ ...balance('map-4', 'product-3', 'Warehouse product', 'SKU-3', 'KG'), warehouseId: 'wh-2' }], page: 0, size: 25, totalElements: 1, totalPages: 1 }));
    await fixture.whenStable();
    expect(fixture.nativeElement.textContent).toContain('Warehouse product · SKU-3');
    expect(fixture.nativeElement.textContent).not.toContain('Second page product');
    expect(fixture.nativeElement.textContent).toContain('2.500006 KG');
    expect(http.match(request => request.url.startsWith('/api/products/'))).toHaveLength(0);
    http.verify();
  });

  it('shows the balance request error and retries it when asked', async () => {
    const { http, fixture } = setup();
    flushWarehouses(http);
    http.expectOne(request => request.url === '/api/inventory/balances').flush({ detail: 'Inventory unavailable.' }, { status: 503, statusText: 'Service Unavailable' });
    await fixture.whenStable();
    expect(fixture.nativeElement.textContent).toContain('503 Service Unavailable');

    fixture.nativeElement.querySelector('[role="alert"] button').click();
    http.expectOne(request => request.url === '/api/inventory/balances').flush('{"content":[],"page":0,"size":25,"totalElements":0,"totalPages":0}');
    await fixture.whenStable();
    http.verify();
  });

  it('renders movement product details and units directly from the authorized movement response', async () => {
    const { http, fixture } = setup('movements');
    flushWarehouses(http);
    const movements = http.expectOne(request => request.url === '/api/inventory/movements' && request.params.get('warehouseId') === 'wh-1');
    movements.flush(JSON.stringify({
      content: [{
        id: 'movement-1', mappingId: 'map-1', productId: 'product-1', warehouseId: 'wh-1',
        productName: 'Movement product', productSku: 'SKU-M', baseUnitCode: 'EA',
        sequenceNumber: 1, movementType: 'OPENING_STOCK', occurredAt: '2026-12-09T00:00:00Z',
        sellableDelta: '2.5', damagedDelta: '0', quarantinedDelta: '0',
        sellableAfter: '2.5', damagedAfter: '0', quarantinedAfter: '0', valuationStatus: 'UNVALUED', reason: 'Initial stock',
      }], page: 0, size: 25, totalElements: 1, totalPages: 1,
    }));
    await fixture.whenStable();
    const content = fixture.nativeElement.textContent as string;
    expect(content).toContain('Movement product · SKU-M');
    expect(content).toContain('Sellable +2.5 EA');
    expect(content).toContain('Sellable 2.5 EA');
    expect(content).not.toContain('Loading product');
    expect(http.match(request => request.url.startsWith('/api/products/'))).toHaveLength(0);
    http.verify();
  });
});
