import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { SupplierApiService } from './supplier-api.service';
import { SupplierPage } from './supplier.models';

describe('SupplierApiService', () => {
  let api: SupplierApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    api = TestBed.inject(SupplierApiService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('requests a server-filtered supplier page using the documented query names', () => {
    let response: SupplierPage | undefined;
    api.list({ search: 'Deccan', lifecycleStatus: 'ACTIVE', page: 2, size: 25, gstin: '29AABCD1234E1Z5' }).subscribe((page) => response = page);
    const request = http.expectOne((candidate) => candidate.url === '/api/suppliers');

    expect(request.request.method).toBe('GET');
    expect(request.request.headers.get('API-Version')).toBe('1.0');
    expect(request.request.params.keys().sort()).toEqual(['gstin', 'lifecycleStatus', 'page', 'search', 'size']);
    expect(request.request.params.get('search')).toBe('Deccan');
    expect(request.request.params.get('lifecycleStatus')).toBe('ACTIVE');
    expect(request.request.params.get('page')).toBe('2');
    expect(request.request.params.get('size')).toBe('25');
    expect(request.request.params.get('gstin')).toBe('29AABCD1234E1Z5');
    const page: SupplierPage = { content: [], page: 2, size: 25, totalElements: 0 };
    request.flush(page);
    expect(response).toEqual(page);
  });

  it('omits blank filters and uses only the requested page and size', () => {
    api.list({ search: ' ', lifecycleStatus: '', page: 0, size: 5 }).subscribe();
    const request = http.expectOne((candidate) => candidate.url === '/api/suppliers');
    expect(request.request.params.keys().sort()).toEqual(['page', 'size']);
    request.flush({ content: [], page: 0, size: 5, totalElements: 0 });
  });

  it('loads one supplier by its direct UUID route', () => {
    const id = '8f9c45b7-1f6a-4dd4-8d5f-5656d29f0412';
    api.get(id).subscribe();
    const request = http.expectOne(`/api/suppliers/${id}`);
    expect(request.request.method).toBe('GET');
    expect(request.request.headers.get('API-Version')).toBe('1.0');
    request.flush({ id, supplierCode: 'SUP-000001', lifecycleStatus: 'ACTIVE' });
  });

  it('creates a supplier through the versioned business API', () => {
    const body = { legalName: null, tradingName: null, supplierType: null, gstRegistrationStatus: 'UNCONFIGURED', gstin: null, description: null, paymentTermType: null, creditDays: null, leadTimeDays: null, minimumOrderValue: null, internalNotes: null };
    api.create(body).subscribe();
    const request = http.expectOne('/api/suppliers');
    expect(request.request.method).toBe('POST');
    expect(request.request.headers.get('API-Version')).toBe('1.0');
    expect(request.request.body).toEqual(body);
    request.flush({ id: 'supplier-id', supplierCode: 'SUP-000001' });
  });

  it('checks preliminary offer eligibility using the exact decimal request body', () => {
    const id = '8f9c45b7-1f6a-4dd4-8d5f-5656d29f0412';
    api.eligibility(id, '12.500000').subscribe();
    const request = http.expectOne(`/api/supplier-offers/${id}/eligibility`);
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({ requiredBaseQuantity: '12.500000' });
    expect(request.request.headers.get('API-Version')).toBe('1.0');
    request.flush({ offerId: id, eligible: false, blockers: [], purchaseUnit: 'EA', conversionFactor: '1', minimumOrderQuantity: '1', orderIncrement: '1', effectiveLeadTimeDays: null });
  });

  it('loads immutable quotation versions for one offer', () => {
    const id = '8f9c45b7-1f6a-4dd4-8d5f-5656d29f0412';
    api.quotationHistory(id).subscribe();
    const request = http.expectOne(`/api/supplier-offers/${id}/quotation-history`);
    expect(request.request.method).toBe('GET');
    expect(request.request.headers.get('API-Version')).toBe('1.0');
    request.flush([]);
  });

  it('sends supplier edit, approval and lifecycle commands with optimistic versions', () => {
    const id = 'supplier-id';
    const update = { legalName: 'Fictional Components', expectedVersion: 4 };
    api.update(id, update as never).subscribe();
    let request = http.expectOne(`/api/suppliers/${id}`);
    expect(request.request.method).toBe('PUT');
    expect(request.request.body.expectedVersion).toBe(4);
    request.flush({ id, version: 5 });

    api.submit(id, 5).subscribe();
    request = http.expectOne(`/api/suppliers/${id}/approval-submissions`);
    expect(request.request.body).toEqual({ expectedVersion: 5 });
    request.flush({ id, version: 6 });

    api.decide(id, 6, 'APPROVED', 'Independent review').subscribe();
    request = http.expectOne(`/api/suppliers/${id}/approval-decisions`);
    expect(request.request.body).toEqual({ submittedVersion: 6, decision: 'APPROVED', reason: 'Independent review' });
    request.flush({ id, version: 7 });

    api.transition(id, 'suspensions', { expectedVersion: 7, reason: 'Compliance hold' }).subscribe();
    request = http.expectOne(`/api/suppliers/${id}/suspensions`);
    expect(request.request.body.expectedVersion).toBe(7);
    request.flush({ id, version: 8, lifecycleStatus: 'SUSPENDED' });
  });

  it('maps contact, address and sensitive amendment operations to their versioned supplier routes', () => {
    const id = 'supplier-id';
    api.addContact(id, { name: 'Primary', designation: null, email: 'fictional@example.test', phone: null, primary: true }).subscribe();
    let request = http.expectOne(`/api/suppliers/${id}/contacts`);
    expect(request.request.method).toBe('POST');
    request.flush('contact-id');
    api.replaceContact(id, 'contact-id', { name: 'Updated Primary', designation: null, email: 'fictional@example.test', phone: null, primary: true }).subscribe();
    request = http.expectOne(`/api/suppliers/${id}/contacts/contact-id`);
    expect(request.request.method).toBe('PUT');
    request.flush('contact-id');
    api.deactivateContact(id, 'contact-id', 'No longer used').subscribe();
    request = http.expectOne(`/api/suppliers/${id}/contacts/contact-id/deactivations`);
    expect(request.request.body).toEqual({ reason: 'No longer used' });
    request.flush(null);

    api.addAddress(id, { type: 'REGISTERED', line1: '1 Demo Road', line2: null, city: 'Pune', state: 'Maharashtra', postalCode: '411001', defaultAddress: true }).subscribe();
    request = http.expectOne(`/api/suppliers/${id}/addresses`);
    expect(request.request.method).toBe('POST');
    request.flush('address-id');
    api.replaceAddress(id, 'address-id', { type: 'REGISTERED', line1: '2 Demo Road', line2: null, city: 'Pune', state: 'Maharashtra', postalCode: '411001', defaultAddress: true }).subscribe();
    request = http.expectOne(`/api/suppliers/${id}/addresses/address-id`);
    expect(request.request.method).toBe('PUT');
    request.flush('address-id');
    api.deactivateAddress(id, 'address-id', 'Address superseded').subscribe();
    request = http.expectOne(`/api/suppliers/${id}/addresses/address-id/deactivations`);
    expect(request.request.body).toEqual({ reason: 'Address superseded' });
    request.flush(null);

    api.submitAmendment(id, { legalName: 'Updated Demo Name', reason: 'Legal correction' }).subscribe();
    request = http.expectOne(`/api/suppliers/${id}/amendments`);
    expect(request.request.method).toBe('POST');
    expect(request.request.body.reason).toBe('Legal correction');
    request.flush('amendment-id');
    api.decideAmendment(id, 'amendment-id', 'APPROVED', 'Verified').subscribe();
    request = http.expectOne(`/api/suppliers/${id}/amendments/amendment-id/decisions`);
    expect(request.request.body).toEqual({ decision: 'APPROVED', reason: 'Verified' });
    request.flush({ id, legalName: 'Updated Demo Name' });
  });

  it('covers offer, quotation and preferred selection writes and preserves conflicts', () => {
    const offerId = 'offer-id';
    const productId = 'product-id';
    api.createOffer({ supplierId: 'supplier-id', productId, purchaseUnitCode: 'BOX', minimumOrderQuantity: '2.000000', orderIncrement: '1.000000' }).subscribe();
    let request = http.expectOne('/api/supplier-offers');
    expect(request.request.method).toBe('POST');
    request.flush({ id: offerId, version: 0 });

    api.updateOffer(offerId, { expectedVersion: 0, reason: 'Correct terms' }).subscribe();
    request = http.expectOne(`/api/supplier-offers/${offerId}`);
    expect(request.request.method).toBe('PUT');
    request.flush({ id: offerId, version: 1 });

    api.replaceQuotation(offerId, { expectedOfferVersion: 1, pricePerPurchaseUnit: '125.50', reason: 'New quote' }).subscribe();
    request = http.expectOne(`/api/supplier-offers/${offerId}/quotation`);
    expect(request.request.method).toBe('PUT');
    request.flush({ id: 'quote-id', version: 1 });

    api.selectPreferred(productId, offerId, 0, 'Approved supplier choice').subscribe();
    request = http.expectOne(`/api/products/${productId}/preferred-offer`);
    expect(request.request.method).toBe('PUT');
    expect(request.request.body).toEqual({ offerId, expectedSelectionVersion: 0, reason: 'Approved supplier choice' });
    request.flush({ productId, selectedOfferId: offerId, selectionVersion: 1 });

    let conflictStatus = 0;
    api.selectPreferred(productId, offerId, 0, 'Stale choice').subscribe({ error: (error) => conflictStatus = error.status });
    request = http.expectOne(`/api/products/${productId}/preferred-offer`);
    request.flush({ title: 'Conflict', detail: 'The selection changed.' }, { status: 409, statusText: 'Conflict' });
    expect(conflictStatus).toBe(409);
  });
});
