import { TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import { EmployeeApiService } from './employee-api.service';

describe('EmployeeApiService', () => {
  let api: EmployeeApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    api = TestBed.inject(EmployeeApiService);
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  it('uses only supported employee directory filters and page fields', async () => {
    const result = new Promise((resolve) => api.list({ search: 'A-104', lifecycle: 'PENDING_ACTIVATION', role: 'WAREHOUSE_STAFF', warehouse: 'warehouse-1', page: 2, size: 25 }).subscribe(resolve));
    const request = http.expectOne('/api/employees?search=A-104&lifecycle=PENDING_ACTIVATION&role=WAREHOUSE_STAFF&warehouse=warehouse-1&page=2&size=25');
    expect(request.request.method).toBe('GET');
    request.flush({ items: [], page: 2, size: 25, total: 30 });
    expect(await result).toMatchObject({ total: 30, items: [] });
  });

  it('creates an account without inventing activation delivery or password behavior', async () => {
    const result = new Promise((resolve) => api.create({ employeeCode: 'E-104', email: 'person@example.test', firstName: 'Person', lastName: null, phone: null, designation: null }).subscribe(resolve));
    const csrf = http.expectOne('/api/auth/csrf');
    csrf.flush({ headerName: 'X-XSRF-TOKEN', token: 'csrf-token' });
    const request = http.expectOne('/api/employees');
    expect(request.request.method).toBe('POST');
    expect(request.request.headers.get('X-XSRF-TOKEN')).toBe('csrf-token');
    expect(request.request.body).toEqual({ employeeCode: 'E-104', email: 'person@example.test', firstName: 'Person', lastName: null, phone: null, designation: null });
    request.flush({ id: 'employee-1', employeeCode: 'E-104', email: 'person@example.test', firstName: 'Person', lastName: null, phone: null, designation: null, lifecycleStatus: 'PENDING_ACTIVATION', accountLocked: false }, { status: 201, statusText: 'Created' });
    expect(await result).toMatchObject({ lifecycleStatus: 'PENDING_ACTIVATION' });
  });

  it('reauthenticates before a five-minute global-grant mutation and sends its reason', () => {
    api.reauthenticate('current-password').subscribe();
    http.expectOne('/api/auth/csrf').flush({ headerName: 'X-XSRF-TOKEN', token: 'csrf-token' });
    const proof = http.expectOne('/api/auth/reauthenticate');
    expect(proof.request.body).toEqual({ currentPassword: 'current-password' });
    proof.flush(null);
    api.grantGlobal('employee-1', 'AUDITOR', 'Approved audit assignment').subscribe();
    http.expectOne('/api/auth/csrf').flush({ headerName: 'X-XSRF-TOKEN', token: 'csrf-token' });
    const grant = http.expectOne('/api/employees/employee-1/global-grants');
    expect(grant.request.body).toEqual({ role: 'AUDITOR', reason: 'Approved audit assignment' });
    expect(grant.request.headers.get('X-XSRF-TOKEN')).toBe('csrf-token');
    grant.flush({ id: 'grant-1' }, { status: 201, statusText: 'Created' });
  });
});
