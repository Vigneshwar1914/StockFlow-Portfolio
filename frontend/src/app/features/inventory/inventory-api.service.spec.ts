import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { InventoryApiService } from './inventory-api.service';

describe('InventoryApiService', () => {
  let api: InventoryApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    api = TestBed.inject(InventoryApiService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('preserves inventory quantities as exact strings and exposes the balance version', () => {
    api.balances('warehouse-1').subscribe((page) => {
      expect(page.content[0].availableQuantity).toBe('1234567890123.123456');
      expect(page.content[0].balanceVersion).toBe(17);
    });
    const request = http.expectOne((r) => r.url === '/api/inventory/balances');
    request.flush(
      '{"content":[{"mappingId":"map-1","productId":"product-1","warehouseId":"warehouse-1","mappingStatus":"ENABLED","sellableQuantity":1234567890124.123456,"damagedQuantity":0,"quarantinedQuantity":0,"physicalQuantity":1234567890124.123456,"availableQuantity":1234567890123.123456,"availabilityBasis":"SELLABLE_MINUS_ACTIVE_RESERVATIONS","valuationStatus":"VALUED","carryingValue":15.25,"balanceVersion":17}],"page":0,"size":25,"totalElements":1,"totalPages":1}',
      { headers: { 'Content-Type': 'application/json' } },
    );
  });

  it('searches product mappings by warehouse and enabled lifecycle state', () => {
    api.mappings({ warehouseId: 'warehouse-1', lifecycleStatus: 'ENABLED', page: 0, size: 100 }).subscribe();
    const request = http.expectOne((r) => r.url === '/api/product-warehouse-mappings');
    expect(request.request.method).toBe('GET');
    expect(request.request.params.get('warehouseId')).toBe('warehouse-1');
    expect(request.request.params.get('lifecycleStatus')).toBe('ENABLED');
    request.flush({ content: [], page: 0, size: 100, totalElements: 0 });
  });
});
