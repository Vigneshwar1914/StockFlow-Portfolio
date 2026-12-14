import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { CustomerApiService } from './customer-api.service';

describe('CustomerApiService', () => {
  let api: CustomerApiService;
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    api = TestBed.inject(CustomerApiService);
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());
  it('uses backend search, status and server pagination for global customer records', () => {
    api.list({ search: 'Deccan', status: 'ACTIVE', page: 1, size: 25 }).subscribe();
    const req = http.expectOne((r) => r.url === '/api/customers');
    expect(req.request.method).toBe('GET');
    expect(req.request.params.keys().sort()).toEqual(['page', 'search', 'size', 'status']);
    expect(req.request.params.get('search')).toBe('Deccan');
    req.flush({ content: [], page: 1, size: 25, totalElements: 0 });
  });
  it('creates using only the supported identity, contact, tax, terms and address contract', () => {
    const body = {
      legalName: 'Northwind Ltd',
      contactName: 'Asha',
      email: 'asha@example.test',
      phone: '9000000000',
      gstin: null,
      paymentTerms: 'Net 30',
      billingLine1: '1 Main Rd',
      billingLine2: null,
      billingCity: 'Pune',
      billingState: 'MH',
      billingPostalCode: '411001',
      shippingLine1: '2 Main Rd',
      shippingLine2: null,
      shippingCity: 'Pune',
      shippingState: 'MH',
      shippingPostalCode: '411002',
    };
    api.create(body).subscribe();
    const req = http.expectOne('/api/customers');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual(body);
    req.flush({ id: 'c-1', customerCode: 'CUS-1', status: 'DRAFT' });
  });
});
