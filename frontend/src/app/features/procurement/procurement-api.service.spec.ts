import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ProcurementApiService } from './procurement-api.service';

describe('ProcurementApiService', () => {
  let api: ProcurementApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    api = TestBed.inject(ProcurementApiService);
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  it('loads a server paginated purchase order page with supported filters', () => {
    api.purchaseOrders({ warehouseId: 'w-1', supplierId: 's-1', status: 'APPROVED', page: 2, size: 25 }).subscribe();
    const req = http.expectOne((r) => r.url === '/api/purchase-orders');
    expect(req.request.method).toBe('GET');
    expect(req.request.params.keys().sort()).toEqual(['page', 'size', 'status', 'supplierId', 'warehouseId']);
    req.flush({ content: [], page: 2, size: 25, totalElements: 0, totalPages: 0 });
  });

  it('posts receipts with exact decimal strings and the supplied idempotency key', () => {
    const body = { purchaseOrderId: 'po-1', expectedOrderVersion: 3, idempotencyKey: 'key-1', reason: 'Delivery', lines: [{ purchaseOrderLineId: 'line-1', deliveredQuantity: '3.250000', acceptedQuantity: '2.000000', damagedQuantity: '1.000000', rejectedQuantity: '0.250000' }] };
    api.createReceipt(body).subscribe();
    const req = http.expectOne('/api/goods-receipts');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual(body);
    req.flush({ id: 'gr-1' });
  });
});
