import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { CatalogueApiService } from './catalogue-api.service';

describe('CatalogueApiService', () => {
  let api: CatalogueApiService;
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    api = TestBed.inject(CatalogueApiService);
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  it('uses the supported product search, category, status and pagination query contract', () => {
    api.products({ search: 'tea', categoryId: 'cat-1', status: 'ACTIVE', page: 2, size: 5 }).subscribe();
    const request = http.expectOne((req) => req.url === '/api/products');
    expect(request.request.params.get('search')).toBe('tea');
    expect(request.request.params.get('categoryId')).toBe('cat-1');
    expect(request.request.params.get('status')).toBe('ACTIVE');
    expect(request.request.params.get('page')).toBe('2');
    expect(request.request.params.get('size')).toBe('5');
    expect(request.request.headers.get('API-Version')).toBe('1.0');
    request.flush({ items: [], page: 2, size: 5, total: 0 });
  });

  it('posts lifecycle reasons together with the current version', () => {
    api.transitionProduct('p-1', 'deactivation', 7, 'No longer sold').subscribe();
    const request = http.expectOne('/api/products/p-1/deactivation');
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({ expectedVersion: 7, reason: 'No longer sold' });
    request.flush({ id: 'p-1', version: 8, status: 'INACTIVE' });
  });

  it('reads commercial configuration only through the field-filtered backend contract', () => {
    api.productCommercial('p-1').subscribe();
    const request = http.expectOne('/api/products/p-1/commercial');
    expect(request.request.method).toBe('GET');
    expect(request.request.headers.get('API-Version')).toBe('1.0');
    request.flush({ productId: 'p-1', standardSellingPrice: '125.00', purchaseReferenceCost: null, currency: 'INR', version: 4 });
  });

  it('loads unit choices from the approved organization unit catalog', () => {
    api.units().subscribe();
    const request = http.expectOne('/api/units');
    expect(request.request.method).toBe('GET');
    request.flush([{ code: 'EA', displayName: 'Each', classification: 'WHOLE', maximumFractionalDigits: 0 }]);
  });

  it('writes selling prices with the server version and required audit reason', () => {
    api.setSellingPrice('p-1', { value: '125.50', expectedVersion: 4, reason: 'Approved price update' }).subscribe();
    const request = http.expectOne('/api/products/p-1/commercial/standard-selling-price');
    expect(request.request.method).toBe('PUT');
    expect(request.request.body).toEqual({ value: '125.50', expectedVersion: 4, reason: 'Approved price update' });
    request.flush({ productId: 'p-1', standardSellingPrice: '125.50', version: 5 });
  });

  it('reparents a category with its expected version and audit reason', () => {
    api.reparentCategory('cat-1', { parentId: null, reason: 'Return to root', expectedVersion: 8 }).subscribe();
    const request = http.expectOne('/api/categories/cat-1/parent');
    expect(request.request.method).toBe('PUT');
    expect(request.request.body).toEqual({ parentId: null, reason: 'Return to root', expectedVersion: 8 });
    expect(request.request.headers.get('API-Version')).toBe('1.0');
    request.flush({ id: 'cat-1', parentId: null, version: 9 });
  });
});
