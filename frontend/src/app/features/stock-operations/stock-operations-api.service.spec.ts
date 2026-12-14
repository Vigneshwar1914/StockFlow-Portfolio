import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { StockOperationsApiService } from './stock-operations-api.service';

describe('StockOperationsApiService', () => {
  let api: StockOperationsApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    api = TestBed.inject(StockOperationsApiService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('lists transfers within one authorized warehouse and server page', () => {
    api.transfers({ warehouseId: 'source-1', status: 'IN_TRANSIT', page: 2, size: 25 }).subscribe();
    const request = http.expectOne((r) => r.url === '/api/warehouse-transfers');
    expect(request.request.method).toBe('GET');
    expect(request.request.params.keys().sort()).toEqual(['page', 'size', 'status', 'warehouseId']);
    expect(request.request.params.get('warehouseId')).toBe('source-1');
    request.flush({ content: [], page: 2, size: 25, totalElements: 0, totalPages: 0 });
  });

  it('creates transfers with the server contract and supplied idempotency key', () => {
    const body = {
      idempotencyKey: 'key-1',
      sourceWarehouseId: 'source-1',
      destinationWarehouseId: 'destination-1',
      lines: [{ productId: 'product-1', quantity: '1.250000' }],
      reason: 'Rebalance stock',
    };
    api.createTransfer(body).subscribe();
    const request = http.expectOne('/api/warehouse-transfers');
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual(body);
    request.flush({ id: 'transfer-1', status: 'DRAFT' });
  });

  it('posts dispatch and receipt as separate idempotent operations', () => {
    const body = {
      idempotencyKey: 'post-key',
      lines: [{ transferLineId: 'line-1', quantity: '0.750000' }],
      reason: 'Counted at the dock',
    };
    api.dispatch('transfer-1', body).subscribe();
    const dispatch = http.expectOne('/api/warehouse-transfers/transfer-1/dispatches');
    expect(dispatch.request.method).toBe('POST');
    expect(dispatch.request.body).toEqual(body);
    dispatch.flush({ id: 'transfer-1', status: 'IN_TRANSIT' });

    api.receive('transfer-1', body).subscribe();
    const receipt = http.expectOne('/api/warehouse-transfers/transfer-1/receipts');
    expect(receipt.request.method).toBe('POST');
    expect(receipt.request.body).toEqual(body);
    receipt.flush({ id: 'transfer-1', status: 'RECEIVED' });
  });

  it('submits adjustments and opening stock to their distinct approval APIs', () => {
    const adjustment = {
      idempotencyKey: 'adjust-key',
      mappingId: 'mapping-1',
      warehouseId: 'warehouse-1',
      expectedBalanceVersion: 7,
      sellableDelta: '-2.000000',
      damagedDelta: '2.000000',
      quarantinedDelta: '0.000000',
      unitCost: null,
      reason: 'Reclassify counted damage',
    };
    api.createAdjustment(adjustment).subscribe();
    const correction = http.expectOne('/api/inventory/adjustments');
    expect(correction.request.method).toBe('POST');
    expect(correction.request.body).toEqual(adjustment);
    correction.flush({ id: 'adjustment-1', status: 'PENDING' });

    const opening = {
      mappingId: 'mapping-1',
      warehouseId: 'warehouse-1',
      quantity: '10.000000',
      unitCost: '2.500000',
      expectedBalanceVersion: 7,
      idempotencyKey: 'opening-key',
      reason: 'Approved starting stock',
    };
    api.createOpeningStock(opening).subscribe();
    const request = http.expectOne('/api/inventory/opening-stock');
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual(opening);
    request.flush({ id: 'opening-1', status: 'PENDING' });
  });
});
