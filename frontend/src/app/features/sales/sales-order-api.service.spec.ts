import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { SalesOrderApiService } from './sales-order-api.service';

describe('SalesOrderApiService', () => {
  let api: SalesOrderApiService;
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    api = TestBed.inject(SalesOrderApiService);
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());
  it('loads warehouse and lifecycle filtered server pages', () => {
    api.list({ warehouseId: 'w-1', status: 'CONFIRMED', page: 2, size: 25 }).subscribe();
    const req = http.expectOne((r) => r.url === '/api/sales-orders');
    expect(req.request.method).toBe('GET');
    expect(req.request.params.keys().sort()).toEqual(['page', 'size', 'status', 'warehouseId']);
    req.flush({ content: [], page: 2, size: 25, totalElements: 0 });
  });
  it('dispatches with the stable idempotency key and exact per-line decimal strings', () => {
    const body = {
      idempotencyKey: 'stable-key',
      reason: 'Customer delivery',
      lines: [{ orderLineId: 'line-1', quantity: '1.250000' }],
    };
    api.dispatch('so-1', body).subscribe();
    const req = http.expectOne('/api/sales-orders/so-1/dispatches');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual(body);
    req.flush({ id: 'd-1', dispatchNumber: 'DSP-1' });
  });
});
