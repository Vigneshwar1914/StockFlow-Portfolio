import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';
import { CurrentEmployee, GlobalCapability } from '../../core/auth/auth.models';
import { SupplierListComponent } from './supplier-list.component';
import { SupplierPage } from './supplier.models';

const profile = (capabilities?: readonly GlobalCapability[]): CurrentEmployee => ({
  id: 'employee-id', employeeCode: 'AUD-1', email: 'auditor@example.test', firstName: null, lastName: null, roles: [],
  ...(capabilities === undefined ? {} : { globalCapabilities: capabilities }),
});

const row = (id: number, lifecycleStatus: SupplierPage['content'][number]['lifecycleStatus'] = 'ACTIVE') => ({
  id: `00000000-0000-4000-8000-${String(id).padStart(12, '0')}`,
  supplierCode: `SUP-${String(id).padStart(6, '0')}`, legalName: `Supplier ${id}`, tradingName: null,
  supplierType: 'MANUFACTURER', gstRegistrationStatus: 'REGISTERED', gstin: '29AABCD1234E1Z5',
  description: null, paymentTermType: 'IMMEDIATE', creditDays: null, leadTimeDays: 3,
  minimumOrderValue: '1000.00', internalNotes: 'restricted note', lifecycleStatus, version: 0, duplicateWarnings: [],
});

describe('SupplierListComponent', () => {
  let http: HttpTestingController;

  async function create(capabilities?: readonly GlobalCapability[]) {
    const employee = signal<CurrentEmployee | null>(profile(capabilities));
    await TestBed.configureTestingModule({
      imports: [SupplierListComponent],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting(), { provide: AuthService, useValue: { currentEmployee: employee } }],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(SupplierListComponent);
    fixture.detectChanges();
    return fixture;
  }

  afterEach(() => { http?.verify(); TestBed.resetTestingModule(); vi.useRealTimers(); });

  it('loads the first server page and shows loading before the API responds', async () => {
    const fixture = await create(['CATALOGUE_READ']);
    expect(fixture.nativeElement.querySelector('[role="status"]').textContent).toContain('Loading suppliers');
    const request = http.expectOne((candidate) => candidate.url === '/api/suppliers');
    expect(request.request.params.get('page')).toBe('0');
    expect(request.request.params.get('size')).toBe('25');
    request.flush({ content: [row(1)], page: 0, size: 25, totalElements: 1 });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Supplier 1');
    expect(fixture.nativeElement.querySelector('a[href="/suppliers/00000000-0000-4000-8000-000000000001"]')).not.toBeNull();
  });

  it('renders all five backend statuses and does not render mutation actions', async () => {
    const fixture = await create(['CATALOGUE_READ']);
    http.expectOne((candidate) => candidate.url === '/api/suppliers').flush({
      content: [row(1, 'DRAFT'), row(2, 'PENDING_APPROVAL'), row(3, 'ACTIVE'), row(4, 'SUSPENDED'), row(5, 'ARCHIVED')],
      page: 0, size: 25, totalElements: 5,
    });
    fixture.detectChanges();
    for (const label of ['Draft', 'Pending approval', 'Active', 'Suspended', 'Archived']) expect(fixture.nativeElement.textContent).toContain(label);
    expect(fixture.nativeElement.textContent).not.toContain('Add supplier');
    expect(fixture.nativeElement.textContent).not.toContain('Edit supplier');
  });

  it('keeps GSTIN out of read-only list rows and does not send GSTIN search parameters', async () => {
    const fixture = await create(['CATALOGUE_READ', 'COMMERCIAL_READ']);
    const request = http.expectOne((candidate) => candidate.url === '/api/suppliers');
    expect(request.request.params.has('gstin')).toBe(false);
    request.flush({ content: [row(1)], page: 0, size: 25, totalElements: 1 });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('29AABCD1234E1Z5');
    expect(fixture.nativeElement.querySelector('[aria-label="Search by GSTIN"]')).toBeNull();
  });

  it('exposes GSTIN search and display only for SUPPLIER_MANAGE', async () => {
    const fixture = await create(['SUPPLIER_MANAGE']);
    expect(fixture.nativeElement.querySelector('[aria-label="Search by GSTIN"]')).not.toBeNull();
    http.expectOne((candidate) => candidate.url === '/api/suppliers').flush({ content: [row(1)], page: 0, size: 25, totalElements: 1 });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('29AABCD1234E1Z5');
    vi.useFakeTimers();
    fixture.componentInstance.gstinControl.setValue('29AABCD1234E1Z5');
    await vi.advanceTimersByTimeAsync(350);
    const filtered = http.expectOne((candidate) => candidate.url === '/api/suppliers' && candidate.params.get('gstin') === '29AABCD1234E1Z5');
    expect(filtered.request.params.get('page')).toBe('0');
    filtered.flush({ content: [row(1)], page: 0, size: 25, totalElements: 1 });
  });

  it('sends debounced search and lifecycle changes to the server and resets the page', async () => {
    const fixture = await create(['CATALOGUE_READ']);
    http.expectOne((candidate) => candidate.url === '/api/suppliers').flush({ content: [row(1)], page: 0, size: 25, totalElements: 26 });
    fixture.detectChanges();
    fixture.componentInstance.page.set(1);
    vi.useFakeTimers();
    fixture.componentInstance.searchControl.setValue('Deccan');
    await vi.advanceTimersByTimeAsync(350);
    const search = http.expectOne((candidate) => candidate.url === '/api/suppliers' && candidate.params.get('search') === 'Deccan');
    expect(search.request.params.get('page')).toBe('0');
    search.flush({ content: [row(1)], page: 0, size: 25, totalElements: 1 });
    fixture.componentInstance.statusControl.setValue('SUSPENDED');
    const filtered = http.expectOne((candidate) => candidate.url === '/api/suppliers' && candidate.params.get('lifecycleStatus') === 'SUSPENDED');
    expect(filtered.request.params.get('search')).toBe('Deccan');
    expect(filtered.request.params.get('page')).toBe('0');
    filtered.flush({ content: [], page: 0, size: 25, totalElements: 0 });
  });

  it('uses five server results per page at mobile width', async () => {
    Object.defineProperty(window, 'innerWidth', { configurable: true, value: 390 });
    const fixture = await create(['CATALOGUE_READ']);
    const request = http.expectOne((candidate) => candidate.url === '/api/suppliers');
    expect(request.request.params.get('size')).toBe('5');
    request.flush({ content: [row(1)], page: 0, size: 5, totalElements: 10 });
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.supplier-cards')).not.toBeNull();
    Object.defineProperty(window, 'innerWidth', { configurable: true, value: 1024 });
  });

  it('uses the compact mobile page size through the card-layout breakpoint', async () => {
    Object.defineProperty(window, 'innerWidth', { configurable: true, value: 740 });
    const fixture = await create(['CATALOGUE_READ']);
    const request = http.expectOne((candidate) => candidate.url === '/api/suppliers');
    expect(request.request.params.get('size')).toBe('5');
    request.flush({ content: [], page: 0, size: 5, totalElements: 0 });
    fixture.detectChanges();
    Object.defineProperty(window, 'innerWidth', { configurable: true, value: 1024 });
  });

  it('shows a distinct empty directory state without inventing an Add action', async () => {
    const fixture = await create(['CATALOGUE_READ']);
    http.expectOne((candidate) => candidate.url === '/api/suppliers').flush({ content: [], page: 0, size: 25, totalElements: 0 });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('No suppliers are available');
    expect(fixture.nativeElement.textContent).not.toContain('Add supplier');
  });

  it('distinguishes forbidden responses and offers a retry', async () => {
    const fixture = await create(['CATALOGUE_READ']);
    http.expectOne((candidate) => candidate.url === '/api/suppliers').flush({ title: 'Forbidden', detail: 'Access is denied.' }, { status: 403, statusText: 'Forbidden' });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('do not have permission');
    fixture.nativeElement.querySelector('[aria-label="Retry loading suppliers"]').click();
    http.expectOne((candidate) => candidate.url === '/api/suppliers').flush({ content: [], page: 0, size: 25, totalElements: 0 });
  });

  it('shows a safe retry state for transient server errors', async () => {
    const fixture = await create(['CATALOGUE_READ']);
    http.expectOne((candidate) => candidate.url === '/api/suppliers').flush({ title: 'Internal Server Error', detail: 'private database detail' }, { status: 500, statusText: 'Internal Server Error' });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Unable to load suppliers');
    expect(fixture.nativeElement.textContent).not.toContain('private database detail');
    fixture.nativeElement.querySelector('[aria-label="Retry loading suppliers"]').click();
    http.expectOne((candidate) => candidate.url === '/api/suppliers').flush({ content: [], page: 0, size: 25, totalElements: 0 });
  });

  it('uses server pagination when moving to the next page', async () => {
    const fixture = await create(['CATALOGUE_READ']);
    http.expectOne((candidate) => candidate.url === '/api/suppliers').flush({ content: [row(1)], page: 0, size: 25, totalElements: 26 });
    fixture.detectChanges();
    fixture.nativeElement.querySelector('[aria-label="Next page"]').click();
    const next = http.expectOne((candidate) => candidate.url === '/api/suppliers' && candidate.params.get('page') === '1');
    expect(next.request.params.get('size')).toBe('25');
    next.flush({ content: [row(26)], page: 1, size: 25, totalElements: 26 });
  });
});
