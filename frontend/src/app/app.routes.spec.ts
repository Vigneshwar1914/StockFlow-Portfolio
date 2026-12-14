import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { RouterTestingHarness } from '@angular/router/testing';
import { provideRouter, Router } from '@angular/router';
import { routes } from './app.routes';
import { AuthService } from './core/auth/auth.service';
import { employeeAdminGuard, supplierReadGuard } from './core/auth/auth.guards';
import { ModulePlaceholderComponent } from './shared/module-placeholder.component';
import { SupplierDetailsComponent } from './features/suppliers/supplier-details.component';

describe('supplier route authorization', () => {
  it('protects both the supplier list and direct detail routes with the capability guard', () => {
    const applicationShell = routes.find((route) => route.path === '');
    const supplierRoutes = applicationShell?.children?.filter((route) => route.path === 'suppliers' || route.path === 'suppliers/:id');

    expect(supplierRoutes?.map((route) => route.path)).toEqual(['suppliers', 'suppliers/:id']);
    expect(supplierRoutes?.every((route) => route.canActivate?.includes(supplierReadGuard))).toBe(true);
  });

  it('routes a roleless Auditor with catalogue read access to supplier details', async () => {
    const applicationShell = routes.find((route) => route.path === '');
    const supplierRoutes = applicationShell?.children?.filter((route) => route.path === 'suppliers' || route.path === 'suppliers/:id') ?? [];
    TestBed.configureTestingModule({
      providers: [
        provideRouter([...supplierRoutes, { path: 'dashboard', component: ModulePlaceholderComponent }]),
        provideHttpClient(), provideHttpClientTesting(),
        { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [], globalCapabilities: ['CATALOGUE_READ', 'COMMERCIAL_READ'] }) } },
      ],
    });
    const harness = await RouterTestingHarness.create();
    const id = '8f9c45b7-1f6a-4dd4-8d5f-5656d29f0412';
    const detail = await harness.navigateByUrl(`/suppliers/${id}`, SupplierDetailsComponent);
    TestBed.inject(HttpTestingController).expectOne(`/api/suppliers/${id}`).flush({
      id, supplierCode: 'SUP-000001', legalName: 'Global Auditor supplier', tradingName: null, supplierType: null,
      gstRegistrationStatus: 'UNCONFIGURED', gstin: null, description: null, paymentTermType: null, creditDays: null,
      leadTimeDays: null, minimumOrderValue: null, internalNotes: null, lifecycleStatus: 'ACTIVE', version: 0,
      duplicateWarnings: [], createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z', addresses: [], contacts: [],
    });

    expect(TestBed.inject(Router).url).toBe(`/suppliers/${id}`);
    expect(detail.supplier()?.legalName).toBe('Global Auditor supplier');
  });

  it('redirects direct supplier routes when only COMMERCIAL_READ is present', async () => {
    const applicationShell = routes.find((route) => route.path === '');
    const supplierRoutes = applicationShell?.children?.filter((route) => route.path === 'suppliers' || route.path === 'suppliers/:id') ?? [];
    TestBed.configureTestingModule({
      providers: [
        provideRouter([...supplierRoutes, { path: 'dashboard', component: ModulePlaceholderComponent }]),
        provideHttpClient(), provideHttpClientTesting(),
        { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [{ role: 'AUDITOR', warehouseId: null }], globalCapabilities: ['COMMERCIAL_READ'] }) } },
      ],
    });
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl('/suppliers/supplier-id', ModulePlaceholderComponent);

    expect(TestBed.inject(Router).url).toBe('/dashboard');
  });
});

describe('UI.16 route authorization', () => {
  it('protects audit history with the global administrator guard and leaves self preferences available to authenticated users', () => {
    const children = routes.find((route) => route.path === '')?.children ?? [];
    const audit = children.find((route) => route.path === 'audit');
    const settings = children.find((route) => route.path === 'settings');
    expect(audit?.canActivate).toContain(employeeAdminGuard);
    expect(settings?.canActivate).toBeUndefined();
  });
});
