import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { AuthService } from '../core/auth/auth.service';
import { CurrentEmployee } from '../core/auth/auth.models';
import { DashboardApiService } from '../features/dashboard/dashboard-api.service';
import { AppShellComponent } from './app-shell.component';

@Component({ standalone: true, template: '' })
class ShellRouteStub {}

describe('AppShellComponent profile', () => {
  it('builds catalogue breadcrumbs without exposing route UUIDs', async () => {
    await TestBed.configureTestingModule({
      imports: [AppShellComponent],
      providers: [
        provideRouter([{ path: 'warehouses/:id/edit', component: ShellRouteStub }]),
        { provide: AuthService, useValue: { currentEmployee: signal(null) } },
        { provide: DashboardApiService, useValue: {} },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(AppShellComponent);
    await fixture.componentInstance.router.navigateByUrl('/warehouses/123e4567-e89b-12d3-a456-426614174000/edit');

    expect(fixture.componentInstance.breadcrumbs.map((crumb) => crumb.label))
      .toEqual(['Catalog', 'Warehouses', 'Edit warehouse']);
    expect(JSON.stringify(fixture.componentInstance.breadcrumbs)).not.toContain('123e4567-e89b-12d3-a456-426614174000');
  });

  it('returns from a purchase order opened by Goods Receipts to that originating list safely', async () => {
    await TestBed.configureTestingModule({
      imports: [AppShellComponent],
      providers: [
        provideRouter([{ path: 'purchase-orders/:id', component: ShellRouteStub }]),
        { provide: AuthService, useValue: { currentEmployee: signal(null) } },
        { provide: DashboardApiService, useValue: {} },
      ],
    }).overrideComponent(AppShellComponent, { set: { template: '' } }).compileComponents();

    const fixture = TestBed.createComponent(AppShellComponent);
    await fixture.componentInstance.router.navigateByUrl('/purchase-orders/po-1?returnTo=%2Fgoods-receipts&page=2&search=Northwind');

    expect(fixture.componentInstance.returnLink).toEqual({ path: '/goods-receipts', label: 'goods receipts' });
    expect(fixture.componentInstance.returnQuery).toEqual({ page: '2', search: 'Northwind' });
  });

  it('ignores untrusted contextual return paths and keeps the module-list fallback', async () => {
    await TestBed.configureTestingModule({
      imports: [AppShellComponent],
      providers: [
        provideRouter([{ path: 'purchase-orders/:id', component: ShellRouteStub }]),
        { provide: AuthService, useValue: { currentEmployee: signal(null) } },
        { provide: DashboardApiService, useValue: {} },
      ],
    }).overrideComponent(AppShellComponent, { set: { template: '' } }).compileComponents();

    const fixture = TestBed.createComponent(AppShellComponent);
    await fixture.componentInstance.router.navigateByUrl('/purchase-orders/po-1?returnTo=https%3A%2F%2Fexample.test');

    expect(fixture.componentInstance.returnLink).toEqual({ path: '/purchase-orders', label: 'purchase orders' });
    expect(fixture.componentInstance.returnQuery).toEqual({});
  });

  it('uses one contextual shell return path for employee access and warehouse details', async () => {
    await TestBed.configureTestingModule({
      imports: [AppShellComponent],
      providers: [
        provideRouter([{ path: 'employees/:id/access', component: ShellRouteStub }, { path: 'warehouses/:id', component: ShellRouteStub }, { path: 'suppliers/:id', component: ShellRouteStub }, { path: 'supplier-offers', component: ShellRouteStub }]),
        { provide: AuthService, useValue: { currentEmployee: signal(null) } },
        { provide: DashboardApiService, useValue: {} },
      ],
    }).overrideComponent(AppShellComponent, { set: { template: '' } }).compileComponents();

    const fixture = TestBed.createComponent(AppShellComponent);
    await fixture.componentInstance.router.navigateByUrl('/employees/employee-7/access');
    expect(fixture.componentInstance.returnLink).toEqual({ path: '/employees/employee-7', label: 'employee' });
    await fixture.componentInstance.router.navigateByUrl('/warehouses/warehouse-2');
    expect(fixture.componentInstance.returnLink).toEqual({ path: '/warehouses', label: 'warehouses' });
    await fixture.componentInstance.router.navigateByUrl('/suppliers/supplier-3');
    expect(fixture.componentInstance.returnLink).toEqual({ path: '/suppliers', label: 'suppliers' });
    await fixture.componentInstance.router.navigateByUrl('/supplier-offers?supplierId=supplier-3');
    expect(fixture.componentInstance.returnLink).toEqual({ path: '/suppliers/supplier-3', label: 'supplier record' });
  });

  it('keeps the collapse control in the compact brand header before independently scrolling navigation', async () => {
    await TestBed.configureTestingModule({
      imports: [AppShellComponent],
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: { currentEmployee: signal(null) } },
        { provide: DashboardApiService, useValue: {} },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(AppShellComponent);
    fixture.detectChanges();
    const header = fixture.nativeElement.querySelector('.sidebar-header');
    const collapse = fixture.nativeElement.querySelector('.collapse-button') as HTMLButtonElement;
    const nav = fixture.nativeElement.querySelector('.nav-groups');

    expect(header.contains(collapse)).toBe(true);
    expect(header.contains(fixture.nativeElement.querySelector('.brand'))).toBe(true);
    expect(header.nextElementSibling).toBe(nav);
    expect(collapse.getAttribute('aria-label')).toBe('Collapse navigation');

    collapse.click();
    fixture.detectChanges();
    expect(collapse.getAttribute('aria-label')).toBe('Expand navigation');
    expect(collapse.getAttribute('aria-expanded')).toBe('false');
  });

  it('omits missing name parts and derives initials from the same visible name', async () => {
    const employee = signal<CurrentEmployee | null>({
      id: 'synthetic-id', employeeCode: 'SYN-1', email: 'ganesh@example.test',
      firstName: 'ganesh', lastName: null, roles: [],
    });
    await TestBed.configureTestingModule({
      imports: [AppShellComponent],
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: { currentEmployee: employee } },
        { provide: DashboardApiService, useValue: {} },
      ],
    }).overrideComponent(AppShellComponent, { set: { template: '' } }).compileComponents();

    const fixture = TestBed.createComponent(AppShellComponent);
    expect(fixture.componentInstance.displayName()).toBe('ganesh');
    expect(fixture.componentInstance.initials()).toBe('G');
  });

  it('uses a safe email fallback when both optional name fields are missing', async () => {
    const employee = signal<CurrentEmployee | null>({
      id: 'synthetic-id', employeeCode: 'SYN-1', email: 'ganesh@example.test',
      firstName: null, lastName: null, roles: [],
    });
    await TestBed.configureTestingModule({
      imports: [AppShellComponent],
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: { currentEmployee: employee } },
        { provide: DashboardApiService, useValue: {} },
      ],
    }).overrideComponent(AppShellComponent, { set: { template: '' } }).compileComponents();

    const fixture = TestBed.createComponent(AppShellComponent);
    expect(fixture.componentInstance.displayName()).toBe('ganesh@example.test');
    expect(fixture.componentInstance.initials()).toBe('GA');
  });

  it('shows Suppliers to a global Auditor with no role scopes from effective capabilities', async () => {
    const employee = signal<CurrentEmployee | null>({
      id: 'auditor-id', employeeCode: 'AUD-1', email: 'auditor@example.test',
      firstName: null, lastName: null, roles: [], globalCapabilities: ['CATALOGUE_READ', 'COMMERCIAL_READ'],
    });
    await TestBed.configureTestingModule({
      imports: [AppShellComponent],
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: { currentEmployee: employee } },
        { provide: DashboardApiService, useValue: {} },
      ],
    }).overrideComponent(AppShellComponent, { set: { template: '' } }).compileComponents();

    const fixture = TestBed.createComponent(AppShellComponent);
    expect(fixture.componentInstance.visibleGroups().flatMap((group) => group.items.map((item) => item.label))).toContain('Suppliers');
  });
});
