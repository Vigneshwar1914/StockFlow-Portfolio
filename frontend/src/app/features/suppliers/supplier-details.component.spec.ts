import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { CurrentEmployee } from '../../core/auth/auth.models';
import { SupplierDetailsComponent } from './supplier-details.component';

const id = '8f9c45b7-1f6a-4dd4-8d5f-5656d29f0412';
const details = {
  id, supplierCode: 'SUP-000001', legalName: 'Deccan Electrical Supplies', tradingName: 'Deccan Electrical',
  supplierType: 'MANUFACTURER', gstRegistrationStatus: 'REGISTERED', gstin: '29AABCD1234E1Z5',
  description: 'Electrical components', paymentTermType: 'CREDIT', creditDays: 30, leadTimeDays: 5,
  minimumOrderValue: '2500.00', internalNotes: 'Restricted terms note', lifecycleStatus: 'ACTIVE',
  createdAt: '2026-11-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z', version: 3,
  addresses: [{ id: 'address-id', type: 'REGISTERED', line1: 'Industrial Area', line2: null, city: 'Pune', state: 'Maharashtra', postalCode: '411001', countryCode: 'IN', defaultAddress: true, active: true }],
  contacts: [{ id: 'contact-id', name: 'Raghavendra Kulkarni', designation: 'Sales', email: 'contact@example.test', phone: '+91 80 4123 7890', primary: true, active: true }],
  duplicateWarnings: [],
};

describe('SupplierDetailsComponent', () => {
  let http: HttpTestingController;

  async function create(capabilities: CurrentEmployee['globalCapabilities']) {
    await TestBed.configureTestingModule({
      imports: [SupplierDetailsComponent],
      providers: [
        provideRouter([]), provideHttpClient(), provideHttpClientTesting(),
        { provide: AuthService, useValue: { currentEmployee: () => ({ id: 'employee-id', employeeCode: 'TEST', email: 'test@example.test', firstName: null, lastName: null, roles: [], globalCapabilities: capabilities }) } },
        { provide: ActivatedRoute, useValue: { paramMap: of(convertToParamMap({ id })), snapshot: { paramMap: convertToParamMap({ id }) } } },
      ],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(SupplierDetailsComponent);
    fixture.detectChanges();
    return fixture;
  }

  afterEach(() => { http?.verify(); TestBed.resetTestingModule(); });

  it('shows loading and then renders the authoritative read-only supplier fields', async () => {
    const fixture = await create(['CATALOGUE_READ']);
    expect(fixture.nativeElement.querySelector('[role="status"]').textContent).toContain('Loading supplier details');
    http.expectOne(`/api/suppliers/${id}`).flush(details);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Deccan Electrical Supplies');
    expect(fixture.nativeElement.textContent).toContain('SUP-000001');
    expect(fixture.nativeElement.textContent).toContain('Active');
    expect(fixture.nativeElement.textContent).not.toContain('Edit supplier');
  });

  it('leaves nested return navigation to the shared application shell', async () => {
    const fixture = await create(['CATALOGUE_READ']);
    http.expectOne(`/api/suppliers/${id}`).flush(details);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelectorAll('a.back-link')).toHaveLength(0);
  });

  it('moves keyboard focus to the supplier heading after details load', async () => {
    const fixture = await create(['CATALOGUE_READ']);
    http.expectOne(`/api/suppliers/${id}`).flush(details);
    fixture.detectChanges();
    expect(fixture.nativeElement.ownerDocument.activeElement).toBe(fixture.nativeElement.querySelector('#supplier-details-title'));
  });

  it('hides GSTIN, contact, address and internal fields for a read-only Auditor even if present in the response', async () => {
    const fixture = await create(['CATALOGUE_READ', 'COMMERCIAL_READ']);
    http.expectOne(`/api/suppliers/${id}`).flush(details);
    fixture.detectChanges();
    const text = fixture.nativeElement.textContent;
    expect(text).not.toContain('29AABCD1234E1Z5');
    expect(text).not.toContain('Raghavendra Kulkarni');
    expect(text).not.toContain('Industrial Area');
    expect(text).not.toContain('Restricted terms note');
    expect(fixture.nativeElement.querySelector('[aria-label="Supplier GSTIN"]')).toBeNull();
  });

  it('shows GSTIN and management-only fields only when SUPPLIER_MANAGE is present', async () => {
    const fixture = await create(['SUPPLIER_MANAGE']);
    http.expectOne(`/api/suppliers/${id}`).flush(details);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('29AABCD1234E1Z5');
    expect(fixture.nativeElement.textContent).toContain('Raghavendra Kulkarni');
    expect(fixture.nativeElement.textContent).toContain('Restricted terms note');
  });

  it('renders a not-found state for 404 and a forbidden state for 403', async () => {
    const fixture = await create(['CATALOGUE_READ']);
    http.expectOne(`/api/suppliers/${id}`).flush({ title: 'Not Found', detail: 'Supplier not found.' }, { status: 404, statusText: 'Not Found' });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Supplier not found');
    TestBed.resetTestingModule();

    const forbidden = await create(['CATALOGUE_READ']);
    http.expectOne(`/api/suppliers/${id}`).flush({ title: 'Forbidden', detail: 'Access is denied.' }, { status: 403, statusText: 'Forbidden' });
    forbidden.detectChanges();
    expect(forbidden.nativeElement.textContent).toContain('do not have permission');
  });

  it('retries a transient detail failure through the active supplier route', async () => {
    const fixture = await create(['CATALOGUE_READ']);
    http.expectOne(`/api/suppliers/${id}`).flush({ detail: 'Server unavailable' }, { status: 503, statusText: 'Unavailable' });
    fixture.detectChanges();
    fixture.nativeElement.querySelector('button').click();
    const retry = http.expectOne(`/api/suppliers/${id}`);
    retry.flush(details);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Deccan Electrical Supplies');
  });
});
