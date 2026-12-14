import { TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import { ReportsApiService } from './reports-api.service';

describe('ReportsApiService', () => {
  let api: ReportsApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    api = TestBed.inject(ReportsApiService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('sends only supported report filters and pagination to preview', async () => {
    const result = new Promise((resolve) => api.preview('inventory-stock', {
      warehouseId: 'warehouse-1', productId: 'product-1', from: '2026-12-01', to: '2026-12-07', status: 'enabled', page: 2, size: 25,
    }).subscribe(resolve));
    http.expectOne('/api/reports/inventory-stock?warehouseId=warehouse-1&productId=product-1&from=2026-12-01&to=2026-12-07&status=enabled&page=2&size=25')
      .flush({ report: 'inventory-stock', headers: ['sku'], content: [], page: 2, size: 25, totalElements: 0, totalPages: 0 });
    expect(await result).toMatchObject({ report: 'inventory-stock', headers: ['sku'] });
  });

  it('requests exports as binary while preserving report filters', async () => {
    const result = new Promise((resolve) => api.export('low-stock', { warehouseId: 'warehouse-1', page: 0, size: 25 }, 'xlsx').subscribe(resolve));
    const request = http.expectOne('/api/reports/low-stock/export?warehouseId=warehouse-1&format=xlsx');
    expect(request.request.responseType).toBe('blob');
    request.flush(new Blob(['xlsx']), { headers: { 'Content-Type': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', 'Content-Disposition': 'attachment; filename="low-stock.xlsx"' } });
    expect(await result).toMatchObject({ filename: 'low-stock.xlsx', contentType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' });
  });
});
