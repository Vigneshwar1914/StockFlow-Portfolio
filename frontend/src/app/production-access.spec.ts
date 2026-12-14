import { TestBed } from '@angular/core/testing';
import { ActivatedRouteSnapshot, CanActivateFn, Router, RouterStateSnapshot, provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { routes } from './app.routes';
import { AuthService } from './core/auth/auth.service';
import { AppShellComponent } from './layout/app-shell.component';
import { DashboardApiService } from './features/dashboard/dashboard-api.service';
import { SupplierOffersComponent } from './features/suppliers/supplier-offers.component';
import { SupplierApiService } from './features/suppliers/supplier-api.service';
import { CatalogueApiService } from './features/catalogue/catalogue-api.service';
import { CustomerApiService } from './features/customers/customer-api.service';
import { CustomerListComponent } from './features/customers/customer-list.component';

const modules = ['purchase-orders', 'sales-orders', 'audit', 'reports', 'customers', 'supplier-offers', 'suppliers'];
const scoped = ['purchase-orders', 'sales-orders', 'reports'];
const cases = [
  ['Super Admin', ['SUPER_ADMIN'], ['CUSTOMER_MANAGE','SUPPLIER_MANAGE','PURCHASE_COST_READ','SELLING_PRICE_READ'], 'dashboard', modules],
  ['Inventory Manager', ['INVENTORY_MANAGER','INVENTORY_MANAGER'], [], 'dashboard', scoped],
  ['Warehouse Staff', ['WAREHOUSE_STAFF'], [], 'dashboard', scoped],
  ['Procurement Manager', [], ['PURCHASE_COST_READ','PURCHASE_COST_MANAGE','SUPPLIER_MANAGE'], 'purchase-orders', ['purchase-orders','suppliers','supplier-offers']],
  ['Sales Manager', [], ['SELLING_PRICE_READ','SELLING_PRICE_MANAGE','CUSTOMER_MANAGE'], 'sales-orders', ['sales-orders','customers']],
  ['Auditor', [], ['CATALOGUE_READ','COMMERCIAL_READ'], 'suppliers', ['suppliers','supplier-offers']],
] as const;

for (const [name, assignments, globalCapabilities, landing, allowed] of cases) {
  describe(name, () => {
    const roles = assignments.map((role, i) => ({ role, warehouseId: role === 'SUPER_ADMIN' ? null : 'w' + i }));
    const list = vi.fn(() => of({content: [], totalElements: 0}));
    beforeEach(() => {
      list.mockClear();
      TestBed.configureTestingModule({ providers: [
        provideRouter([]),
        { provide: AuthService, useValue: { currentEmployee: () => ({ roles, globalCapabilities }) } },
        { provide: DashboardApiService, useValue: {} },
        { provide: CustomerApiService, useValue: { list } },
        { provide: SupplierApiService, useValue: { offers: list } },
        { provide: CatalogueApiService, useValue: {} },
      ] });
    });

    function destination(path: string) {
      const route = routes.find(r => r.children)!.children!.find(r => r.path === path)!;
      for (const guard of route.canActivate ?? []) {
        const result = TestBed.runInInjectionContext(() =>
          (guard as CanActivateFn)({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot));
        if (result !== true) return TestBed.inject(Router).serializeUrl(result as import('@angular/router').UrlTree);
      }
      return '/' + path;
    }

    it('matches sidebar links to authorized modules', () => {
      const shell = TestBed.createComponent(AppShellComponent).componentInstance;
      const links = shell.visibleGroups().flatMap(g => g.items.map(item => item.path));
      for (const path of modules) expect(links.includes('/' + path), path).toBe((allowed as readonly string[]).includes(path));
    });

    it('checks direct URLs and the dashboard landing', () => {
      for (const path of modules) expect(destination(path), path).toBe((allowed as readonly string[]).includes(path) ? '/' + path : '/dashboard');
      expect(destination('dashboard')).toBe('/' + landing);
    });

    if ((allowed as readonly string[]).includes('supplier-offers')) {
      it('only presents a commercial reason for managers with existing offers', () => {
        const fixture = TestBed.createComponent(SupplierOffersComponent);
        fixture.detectChanges();
        expect(fixture.nativeElement.querySelector('.reason-field')).toBeNull();
        fixture.componentInstance.offers.set([{id:'one'} as never]);
        fixture.detectChanges();
        expect(!!fixture.nativeElement.querySelector('.reason-field')).toBe(name !== 'Auditor');
      });
    }
    if ((allowed as readonly string[]).includes('customers')) {
      it('omits empty pagination and respects both page boundaries', () => {
        const fixture = TestBed.createComponent(CustomerListComponent);
        fixture.detectChanges();
        const buttons = () => Array.from<HTMLButtonElement>(fixture.nativeElement.querySelectorAll('.pagination button'));
        buttons().forEach(b => b.click());
        expect(list).toHaveBeenCalledTimes(1);
        expect(buttons()).toHaveLength(0);
        fixture.componentInstance.total.set(26);
        fixture.detectChanges();
        expect(buttons().map(b => b.disabled)).toEqual([true,false]);
        fixture.componentInstance.page.set(1);
        fixture.detectChanges();
        expect(buttons().map(b => b.disabled)).toEqual([false,true]);
      });
    }
  });
}
