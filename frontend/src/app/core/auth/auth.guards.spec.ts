import { ActivatedRouteSnapshot, CanActivateFn, CanMatchFn, RedirectCommand, Route, Router, RouterStateSnapshot, UrlTree, provideRouter } from '@angular/router';
import { TestBed } from '@angular/core/testing';
import { firstValueFrom, Observable, of } from 'rxjs';
import { AuthService } from './auth.service';
import { accountActionsGuard, authenticatedGuard, employeeAdminGuard, guestOnlyGuard, moduleNavigationGuard, supplierManageGuard, supplierReadGuard, inventoryReadGuard, warehouseManageGuard } from './auth.guards';
import { GlobalCapability } from './auth.models';

describe('authentication route guards', () => {
  it('blocks restricted identities from account pages while keeping other employees eligible', () => {
    TestBed.configureTestingModule({ providers: [provideRouter([]),
      { provide: AuthService, useValue: { currentEmployee: () => ({ restrictedAccount: true }) } }] });
    expect(TestBed.runInInjectionContext(() => accountActionsGuard({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot)))
      .toBeInstanceOf(UrlTree);
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [provideRouter([]),
      { provide: AuthService, useValue: { currentEmployee: () => ({ restrictedAccount: false }) } }] });
    expect(TestBed.runInInjectionContext(() => accountActionsGuard({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot)))
      .toBe(true);
  });

  it('redirects protected routes to login with a safe return path when refresh is rejected', async () => {
    const restoreSession = vi.fn(() => of(false));
    TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { restoreSession, accessToken: () => null } }] });
    const result = TestBed.runInInjectionContext(() => (authenticatedGuard as CanActivateFn)({} as ActivatedRouteSnapshot, { url: '/reports' } as RouterStateSnapshot));
    const guardResult = await firstValueFrom(result as Observable<boolean | UrlTree>);
    expect(guardResult).toBeInstanceOf(RedirectCommand);
    const redirect = guardResult as unknown as RedirectCommand;
    const router = TestBed.inject(Router);
    vi.spyOn(router, 'currentNavigation').mockReturnValue({ extras: redirect.navigationBehaviorOptions } as never);
    expect(TestBed.runInInjectionContext(() => guestOnlyGuard({} as Route, [], {} as never))).toBe(true);
    expect(restoreSession).toHaveBeenCalledOnce();
    expect(router.serializeUrl(redirect.redirectTo)).toContain('/auth/login?returnUrl=%2Freports');
  });

  it('keeps a guest on a public authentication route when no session can be restored', async () => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { restoreSession: () => of(false), accessToken: () => null } }] });
    const result = TestBed.runInInjectionContext(() => (guestOnlyGuard as CanMatchFn)({} as Route, [], {} as never));
    expect(await firstValueFrom(result as Observable<boolean | UrlTree>)).toBe(true);
  });

  it('fails closed on direct supplier route access without an effective global capability', () => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [{ role: 'PROCUREMENT_MANAGER', warehouseId: null }], globalCapabilities: [] }) } }] });
    const route = { paramMap: { get: () => 'suppliers' } } as unknown as ActivatedRouteSnapshot;
    const result = TestBed.runInInjectionContext(() => (moduleNavigationGuard as CanActivateFn)(route, {} as RouterStateSnapshot));
    expect(result).toBeInstanceOf(UrlTree);
  });

  it('allows a direct supplier route for an explicitly authorized global Auditor', () => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [], globalCapabilities: ['CATALOGUE_READ', 'COMMERCIAL_READ'] }) } }] });
    const result = TestBed.runInInjectionContext(() => (supplierReadGuard as CanActivateFn)({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot));
    expect(result).toBe(true);
  });

  it('allows supplier master reads with either SUPPLIER_MANAGE or CATALOGUE_READ alone', () => {
    for (const capability of ['SUPPLIER_MANAGE', 'CATALOGUE_READ'] as const) {
      TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [], globalCapabilities: [capability] }) } }] });
      expect(TestBed.runInInjectionContext(() => (supplierReadGuard as CanActivateFn)({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot))).toBe(true);
      TestBed.resetTestingModule();
    }
  });

  it('denies supplier create and edit routes to read-only Auditors', () => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [], globalCapabilities: ['CATALOGUE_READ', 'COMMERCIAL_READ'] }) } }] });
    const result = TestBed.runInInjectionContext(() => (supplierManageGuard as CanActivateFn)({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot));
    expect(result).toBeInstanceOf(UrlTree);
  });

  it('fails closed for COMMERCIAL_READ, PURCHASE_COST_READ, empty or missing capabilities', () => {
    for (const globalCapabilities of [['COMMERCIAL_READ'], ['PURCHASE_COST_READ'], [], undefined] as (GlobalCapability[] | undefined)[]) {
      TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [{ role: 'PROCUREMENT_MANAGER', warehouseId: 'warehouse-id' }], globalCapabilities }) } }] });
      const result = TestBed.runInInjectionContext(() => (supplierReadGuard as CanActivateFn)({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot));
      expect(result).toBeInstanceOf(UrlTree);
      TestBed.resetTestingModule();
    }
  });

  it('requires an explicit global Super Admin scope or an inventory role assigned to a warehouse', () => {
    const cases = [{ roles: [{ role: 'INVENTORY_MANAGER', warehouseId: null }] }];
    for (const employee of cases) {
      TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { currentEmployee: () => employee } }] });
      expect(TestBed.runInInjectionContext(() => inventoryReadGuard({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot))).toBeInstanceOf(UrlTree);
      TestBed.resetTestingModule();
    }
    const scoped = { roles: [{ role: 'INVENTORY_MANAGER', warehouseId: 'wh-1' }] };
    TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { currentEmployee: () => scoped } }] });
    expect(TestBed.runInInjectionContext(() => inventoryReadGuard({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot))).toBe(true);
    TestBed.resetTestingModule();
    const scopedSales = { roles: [{ role: 'SALES_MANAGER', warehouseId: 'wh-2' }] };
    TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { currentEmployee: () => scopedSales } }] });
    expect(TestBed.runInInjectionContext(() => inventoryReadGuard({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot))).toBe(true);
    TestBed.resetTestingModule();
    const admin = { roles: [{ role: 'SUPER_ADMIN', warehouseId: null }] };
    TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { currentEmployee: () => admin } }] });
    expect(TestBed.runInInjectionContext(() => inventoryReadGuard({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot))).toBe(true);
  });

  it('restricts warehouse writes to the explicit global Super Admin scope', () => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [{ role: 'INVENTORY_MANAGER', warehouseId: 'wh-1' }] }) } }] });
    expect(TestBed.runInInjectionContext(() => warehouseManageGuard({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot))).toBeInstanceOf(UrlTree);
  });

  it('restricts employee administration to a global Super Admin assignment', () => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [{ role: 'SUPER_ADMIN', warehouseId: 'wh-1' }] }) } }] });
    expect(TestBed.runInInjectionContext(() => employeeAdminGuard({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot))).toBeInstanceOf(UrlTree);
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [{ role: 'SUPER_ADMIN', warehouseId: null }] }) } }] });
    expect(TestBed.runInInjectionContext(() => employeeAdminGuard({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot))).toBe(true);
  });
});
