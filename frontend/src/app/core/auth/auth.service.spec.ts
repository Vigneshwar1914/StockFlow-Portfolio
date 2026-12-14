import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { AuthService } from './auth.service';
import { CurrentEmployee, GlobalCapability, canManageSuppliers, canReadSupplierOffers, canReadSuppliers, canSeeSupplierGstin } from './auth.models';

describe('AuthService', () => {
  let auth: AuthService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    auth = TestBed.inject(AuthService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('uses the real CSRF, login, and current-employee contracts without persisting access tokens', async () => {
    localStorage.clear();
    sessionStorage.clear();
    const result = new Promise((resolve, reject) => auth.login({ email: 'synthetic@example.test', password: 'synthetic-test-password' }).subscribe({ next: resolve, error: reject }));

    const csrf = http.expectOne('/api/auth/csrf');
    expect(csrf.request.method).toBe('GET');
    expect(csrf.request.withCredentials).toBe(true);
    csrf.flush({ headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf' });

    const login = http.expectOne('/api/auth/login');
    expect(login.request.method).toBe('POST');
    expect(login.request.headers.get('API-Version')).toBe('1.0');
    expect(login.request.headers.get('X-XSRF-TOKEN')).toBe('synthetic-csrf');
    expect(login.request.body).toEqual({ email: 'synthetic@example.test', password: 'synthetic-test-password' });
    login.flush({ accessToken: 'synthetic-access-token', tokenType: 'Bearer', expiresIn: 600 });

    const current = http.expectOne('/api/employees/me');
    expect(current.request.method).toBe('GET');
    current.flush({ id: 'synthetic-id', employeeCode: 'SYN-1', email: 'synthetic@example.test', firstName: 'Test', lastName: 'User', roles: [{ role: 'INVENTORY_MANAGER', warehouseId: null }], globalCapabilities: ['PRODUCT_MANAGE'] });

    expect(await result).toMatchObject({ firstName: 'Test', roles: [{ role: 'INVENTORY_MANAGER' }], globalCapabilities: ['PRODUCT_MANAGE'] });
    expect(auth.accessToken()).toBe('synthetic-access-token');
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
  });

  it('joins restoration while the employee lookup is pending', () => {
    const results: boolean[] = [];
    auth.restoreSession().subscribe(value => results.push(value));
    http.expectOne('/api/auth/csrf').flush({ token: 'csrf' });
    http.expectOne('/api/auth/refresh').flush({ accessToken: 'fresh' });
    auth.restoreSession().subscribe(value => results.push(value));
    http.expectNone('/api/auth/csrf');
    http.expectOne('/api/employees/me').flush({ id: 'staff', roles: [] });
    expect(results).toEqual([true, true]);
  });

  it('holds the origin-wide refresh lock through the cookie rotation response', async () => {
    let released = false;
    const request = vi.fn(async (_name: string, operation: () => Promise<boolean>) => {
      const value = await operation();
      released = true;
      return value;
    });
    const original = Object.getOwnPropertyDescriptor(navigator, 'locks');
    Object.defineProperty(navigator, 'locks', { configurable: true, value: { request } });
    try {
      const result = new Promise(resolve => auth.refreshSession().subscribe(resolve));
      http.expectOne('/api/auth/csrf').flush({ token: 'csrf' });
      http.expectOne('/api/auth/refresh').flush({ accessToken: 'fresh' });
      expect(await result).toBe(true);
      expect(request).toHaveBeenCalledOnce();
      expect(released).toBe(true);
    } finally {
      if (original) Object.defineProperty(navigator, 'locks', original);
      else Reflect.deleteProperty(navigator, 'locks');
    }
  });

  it('uses the versioned CSRF-protected activation contract with credentials', async () => {
    const activationCode = 'A'.repeat(43);
    const newPassword = 'A secure integration password';
    const result = new Promise<void>((resolve, reject) =>
      auth.activateAccount(activationCode, newPassword).subscribe({ next: () => resolve(), error: reject }));

    const csrf = http.expectOne('/api/auth/csrf');
    expect(csrf.request.method).toBe('GET');
    expect(csrf.request.headers.get('API-Version')).toBe('1.0');
    expect(csrf.request.withCredentials).toBe(true);
    csrf.flush({ headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf' });

    const activation = http.expectOne('/api/auth/activation');
    expect(activation.request.method).toBe('POST');
    expect(activation.request.headers.get('API-Version')).toBe('1.0');
    expect(activation.request.headers.get('X-XSRF-TOKEN')).toBe('synthetic-csrf');
    expect(activation.request.withCredentials).toBe(true);
    expect(activation.request.body).toEqual({ token: activationCode, newPassword });
    activation.flush(null);

    await result;
  });

  it('shares one CSRF-protected refresh request across concurrent callers and keeps the access token in memory', async () => {
    const left = auth.refreshSession();
    const right = auth.refreshSession();
    const values = Promise.all([left, right].map((request) => new Promise<boolean>((resolve) => request.subscribe(resolve))));

    const csrf = http.expectOne('/api/auth/csrf');
    expect(csrf.request.method).toBe('GET');
    csrf.flush({ headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf' });

    const refresh = http.expectOne('/api/auth/refresh');
    expect(refresh.request.method).toBe('POST');
    expect(refresh.request.withCredentials).toBe(true);
    expect(refresh.request.headers.get('X-XSRF-TOKEN')).toBe('synthetic-csrf');
    refresh.flush({ accessToken: 'synthetic-access-token', tokenType: 'Bearer', expiresIn: 600 });
    expect(await values).toEqual([true, true]);
    expect(auth.accessToken()).toBe('synthetic-access-token');
  });

  it('clears an in-memory access token after the refresh cookie is rejected', async () => {
    const result = new Promise<boolean>((resolve) => auth.refreshSession().subscribe(resolve));
    http.expectOne('/api/auth/csrf').flush({ headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf' });
    http.expectOne('/api/auth/refresh').flush({ status: 401, title: 'Unauthorized' }, { status: 401, statusText: 'Unauthorized' });

    expect(await result).toBe(false);
    expect(auth.accessToken()).toBeNull();
    expect(auth.currentEmployee()).toBeNull();
  });

  it('allows supplier master reads for SUPPLIER_MANAGE or CATALOGUE_READ only', () => {
    const employee = (globalCapabilities?: readonly GlobalCapability[]): CurrentEmployee => ({ id: 'x', employeeCode: 'x', email: 'x', firstName: null, lastName: null, roles: [{ role: 'PROCUREMENT_MANAGER', warehouseId: null }], ...(globalCapabilities === undefined ? {} : { globalCapabilities }) });
    expect(canReadSuppliers(employee(['SUPPLIER_MANAGE']))).toBe(true);
    expect(canReadSuppliers(employee(['CATALOGUE_READ']))).toBe(true);
    expect(canReadSuppliers(employee(['CATALOGUE_READ', 'COMMERCIAL_READ']))).toBe(true);
    expect(canReadSuppliers(employee(['COMMERCIAL_READ']))).toBe(false);
    expect(canReadSuppliers(employee(['PURCHASE_COST_READ']))).toBe(false);
    expect(canReadSuppliers(employee([]))).toBe(false);
    expect(canReadSuppliers(employee())).toBe(false);
    expect(canManageSuppliers(null)).toBe(false);
    expect(canManageSuppliers(employee(['SUPPLIER_MANAGE']))).toBe(true);
    expect(canManageSuppliers(employee(['CATALOGUE_READ']))).toBe(false);
  });

  it('keeps offer reading separate from supplier master reading and management', () => {
    const employee = (globalCapabilities: readonly GlobalCapability[]): CurrentEmployee => ({ id: 'x', employeeCode: 'x', email: 'x', firstName: null, lastName: null, roles: [], globalCapabilities });
    expect(canReadSupplierOffers(employee(['SUPPLIER_MANAGE']))).toBe(true);
    expect(canReadSupplierOffers(employee(['COMMERCIAL_READ']))).toBe(true);
    expect(canReadSupplierOffers(employee(['PURCHASE_COST_READ']))).toBe(true);
    expect(canReadSupplierOffers(employee(['CATALOGUE_READ']))).toBe(false);
    expect(canManageSuppliers(employee(['COMMERCIAL_READ']))).toBe(false);
    expect(canManageSuppliers(employee(['PURCHASE_COST_READ']))).toBe(false);
  });

  it('limits supplier GSTIN visibility to SUPPLIER_MANAGE', () => {
    const employee = (globalCapabilities: readonly GlobalCapability[]): CurrentEmployee => ({ id: 'x', employeeCode: 'x', email: 'x', firstName: null, lastName: null, roles: [], globalCapabilities });
    expect(canSeeSupplierGstin(employee(['SUPPLIER_MANAGE']))).toBe(true);
    expect(canSeeSupplierGstin(employee(['CATALOGUE_READ', 'COMMERCIAL_READ']))).toBe(false);
    expect(canSeeSupplierGstin(employee(['COMMERCIAL_READ']))).toBe(false);
    expect(canSeeSupplierGstin(employee(['PURCHASE_COST_READ']))).toBe(false);
    expect(canSeeSupplierGstin(null)).toBe(false);
  });

  it('replaces stale employee permissions with the current capability set after session restoration', async () => {
    auth.accessToken.set(null);
    auth.currentEmployee.set({ id: 'old', employeeCode: 'OLD', email: 'old@example.test', firstName: null, lastName: null, roles: [], globalCapabilities: ['SUPPLIER_MANAGE'] });
    const restored = new Promise<boolean>((resolve) => auth.restoreSession().subscribe(resolve));
    http.expectOne('/api/auth/csrf').flush({ headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf' });
    http.expectOne('/api/auth/refresh').flush({ accessToken: 'fresh-token', tokenType: 'Bearer', expiresIn: 600 });
    http.expectOne('/api/employees/me').flush({ id: 'auditor-id', employeeCode: 'AUD-1', email: 'auditor@example.test', firstName: null, lastName: null, roles: [], globalCapabilities: ['CATALOGUE_READ', 'COMMERCIAL_READ'] });

    expect(await restored).toBe(true);
    expect(auth.currentEmployee()?.id).toBe('auditor-id');
    expect(canManageSuppliers(auth.currentEmployee())).toBe(false);
    expect(canReadSuppliers(auth.currentEmployee())).toBe(true);
  });

  it('fails closed and clears stale capabilities when a refreshed session is revoked', async () => {
    auth.accessToken.set(null);
    auth.currentEmployee.set({ id: 'old', employeeCode: 'OLD', email: 'old@example.test', firstName: null, lastName: null, roles: [], globalCapabilities: ['SUPPLIER_MANAGE'] });
    const restored = new Promise<boolean>((resolve) => auth.restoreSession().subscribe(resolve));
    http.expectOne('/api/auth/csrf').flush({ headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf' });
    http.expectOne('/api/auth/refresh').flush({ status: 401, title: 'Unauthorized' }, { status: 401, statusText: 'Unauthorized' });

    expect(await restored).toBe(false);
    expect(auth.currentEmployee()).toBeNull();
    expect(canReadSuppliers(auth.currentEmployee())).toBe(false);
  });

  it('clears employee roles and capabilities when logout invalidates the session', async () => {
    auth.accessToken.set('synthetic-token');
    auth.currentEmployee.set({ id: 'x', employeeCode: 'x', email: 'x', firstName: null, lastName: null, roles: [], globalCapabilities: ['SUPPLIER_MANAGE'] });
    const result = new Promise<void>((resolve) => auth.logout().subscribe(resolve));
    http.expectOne('/api/auth/csrf').flush({ headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf' });
    const logout = http.expectOne('/api/auth/logout');
    expect(logout.request.headers.get('API-Version')).toBe('1.0');
    expect(logout.request.headers.get('X-XSRF-TOKEN')).toBe('synthetic-csrf');
    logout.flush(null);
    await result;
    expect(auth.currentEmployee()).toBeNull();
    expect(auth.accessToken()).toBeNull();
  });
});
