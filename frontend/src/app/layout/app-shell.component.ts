import { formatAlertDetail } from '../shared/display-format';
import { Component, ElementRef, HostListener, computed, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { MatSnackBarModule } from '@angular/material/snack-bar';
import { AuthService } from '../core/auth/auth.service';
import { navigationForEmployee } from '../core/auth/navigation-access';
import { DashboardApiService } from '../features/dashboard/dashboard-api.service';
import { ContextReturnService } from './context-return.service';
import { AlertPage, dashboardWarehouseScope } from '../features/dashboard/dashboard.models';
import { catchError, of } from 'rxjs';

@Component({
  selector: 'app-shell',
  imports: [RouterOutlet, RouterLink, RouterLinkActive, MatSnackBarModule, DatePipe],
  templateUrl: './app-shell.component.html',
  styleUrl: './app-shell.component.scss',
})
export class AppShellComponent {
  readonly formatAlertDetail = formatAlertDetail;
  private readonly host = inject(ElementRef<HTMLElement>);
  readonly auth = inject(AuthService);
  readonly api = inject(DashboardApiService);
  readonly router = inject(Router);
  private readonly contextReturn = inject(ContextReturnService);
  readonly collapsed = signal(typeof window !== 'undefined' && window.innerWidth <= 1023);
  readonly mobileOpen = signal(false);
  readonly profileOpen = signal(false);
  readonly alertsOpen = signal(false);
  readonly alerts = signal<AlertPage | null>(null);
  readonly alertsLoading = signal(false);
  readonly alertsError = signal('');
  readonly alertCount = computed(() => this.alerts()?.totalElements ?? 0);
  readonly displayName = computed(() => {
    const employee = this.auth.currentEmployee();
    if (!employee) return 'StockFlow user';
    const name = [employee.firstName, employee.lastName]
      .map((part) => part?.trim())
      .filter((part): part is string => !!part)
      .join(' ');
    return name || employee.email?.trim() || 'StockFlow user';
  });
  readonly initials = computed(() => {
    const employee = this.auth.currentEmployee();
    if (!employee) return 'SF';
    const parts = [employee.firstName, employee.lastName]
      .map((part) => part?.trim())
      .filter((part): part is string => !!part);
    if (parts.length) return parts.map((part) => Array.from(part)[0]).slice(0, 2).join('').toUpperCase();
    return employee.email?.trim()?.slice(0, 2).toUpperCase() || 'SF';
  });
  get parentModule(){return this.contextReturn.link;}
  get returnQuery(){return this.contextReturn.queryParams;}
  get returnLink(){return this.contextReturn.link;}
  get pageTitle(): string {
    let leaf=this.router.routerState.snapshot.root;
    while(leaf.firstChild)leaf=leaf.firstChild;
    if(leaf.data['title'])return leaf.data['title'];
    const path = this.router.url.split('?')[0];
    if (path === '/audit') return 'Audit history';
    if (path === '/settings') return 'Settings';
    if (path.startsWith('/employees/')) return path.endsWith('/access') ? 'Manage employee access' : 'Employee details';
    if (path === '/employees/new') return 'Create employee';
    if (path === '/employees') return 'Employee management';
    if (path.startsWith('/suppliers/')) return 'Supplier details';
    if (path === '/suppliers') return 'Suppliers';
    if (path === '/warehouses') return 'Warehouses';
    if (path.startsWith('/warehouses/')) return path.endsWith('/new') ? 'New warehouse' : path.endsWith('/edit') ? 'Edit warehouse' : 'Warehouse details';
    if (path.startsWith('/products')) return path.includes('/new') ? 'Add product' : path.includes('/edit') ? 'Edit product' : path.split('/').length > 2 ? 'Product details' : 'Products';
    if (path.startsWith('/categories')) return path.includes('/new') ? 'Add category' : path.includes('/edit') ? 'Edit category' : 'Categories';
    if (path === '/inventory') return 'Inventory';
    if (path === '/inventory/movements') return 'Stock movement history';
    if (path.startsWith('/inventory/')) return 'Stock details';
    if (path === '/warehouse-transfers') return 'Stock transfers';
    if (path === '/warehouse-transfers/new') return 'Create stock transfer';
    if (path.startsWith('/warehouse-transfers/')) return 'Transfer details';
    if (path === '/stock-adjustments') return 'Stock adjustments';
    if (path === '/stock-adjustments/new') return 'Create stock adjustment';
    if (path.startsWith('/stock-adjustments/')) return 'Adjustment details';
    if (path === '/customers') return 'Customers';
    if (path.startsWith('/customers/')) return 'Customer details';
    if (path === '/sales-orders') return 'Sales orders';
    if (path === '/purchase-orders') return 'Purchase orders';
    if (path === '/goods-receipts') return 'Goods receipts';
    const segment = path.split('/').filter((item) => item.length > 0).at(-1) ?? 'Dashboard';
    return segment.replaceAll('-', ' ');
  }
  get breadcrumbs(): { label: string; path?: string }[] {
    const path = this.router.url.split('?')[0];
    const module = (label: string, parentPath?: string, parentLabel?: string): { label: string; path?: string }[] =>
      parentLabel ? [{ label: parentLabel, path: parentPath }, { label }] : [{ label }];
    const parent=this.parentModule;
    if(parent&&!['/warehouses','/employees','/products'].includes(parent.path))
      return [{label:parent.label,path:parent.path},{label:this.pageTitle}];
    if (path === '/alerts') return [{ label: 'Overview', path: '/dashboard' }, { label: 'Alerts' }];
    if (path === '/dashboard') return [{ label: 'Overview' }, { label: 'Dashboard' }];
    if (path === '/reports') return [{ label: 'Control' }, { label: 'Reports' }];
    if (path === '/audit') return [{ label: 'Control' }, { label: 'Audit history' }];
    if (path === '/settings') return [{ label: 'Control' }, { label: 'Settings' }];
    if (path === '/employees/new') return [{ label: 'Control' }, { label: 'Employees', path: '/employees' }, { label: 'Create employee' }];
    if (path.startsWith('/employees/')) {
      const parent = { label: 'Employees', path: '/employees' };
      return path.endsWith('/access')
        ? [{ label: 'Control', path: '/employees' }, parent, { label: 'Manage access' }]
        : [{ label: 'Control', path: '/employees' }, parent, { label: 'Employee details' }];
    }
    if (path === '/employees') return [{ label: 'Control', path: '/employees' }, { label: 'Employees' }];
    if (path === '/warehouses') return [{ label: 'Catalog' }, { label: 'Warehouses' }];
    if (path.startsWith('/warehouses')) return [{ label: 'Catalog' }, { label: 'Warehouses', path: '/warehouses' }, { label: this.pageTitle }];
    if (path === '/products') return [{ label: 'Catalog' }, { label: 'Products' }];
    if (path.startsWith('/products')) return [{ label: 'Catalog' }, { label: 'Products', path: '/products' }, { label: this.pageTitle }];
    if (path.startsWith('/categories')) return [{ label: 'Catalog', path: '/categories' }, { label: 'Categories' }];
    if (path.startsWith('/inventory')) return module(this.pageTitle, undefined, 'Operations');
    if (path.startsWith('/stock-adjustments')) return module(this.pageTitle, undefined, 'Operations');
    if (path.startsWith('/warehouse-transfers')) return module(this.pageTitle, undefined, 'Operations');
    if (path.startsWith('/suppliers')) return module(this.pageTitle, '/suppliers', 'Catalog');
    if (path.startsWith('/customers')) return module(this.pageTitle, '/customers', 'Catalog');
    if (path.startsWith('/sales-orders')) return module(this.pageTitle, undefined, 'Operations');
    if (path.startsWith('/purchase-orders')) return module(this.pageTitle, undefined, 'Operations');
    if (path.startsWith('/goods-receipts')) return module(this.pageTitle, undefined, 'Operations');
    return [{ label: this.pageTitle }];
  }
  readonly visibleGroups = computed(() => navigationForEmployee(this.auth.currentEmployee()));

  toggleCollapsed(): void { this.collapsed.update((value) => !value); }
  toggleMobile(): void { this.mobileOpen.update((value) => !value); }
  toggleProfile(): void { this.profileOpen.update((value) => !value); this.alertsOpen.set(false); }
  refreshAlerts(): void {
    this.alerts.set(null);
    this.alertsError.set('');
    const scope = dashboardWarehouseScope(this.auth.currentEmployee());
    if (scope.kind === 'none') { this.alertsLoading.set(false); return; }
    const warehouseId = scope.kind === 'organization' ? undefined : scope.warehouseIds[0];
    this.alertsLoading.set(true);
    this.api.alerts(0, 8, warehouseId).pipe(catchError(() => { this.alertsError.set('Alerts are unavailable right now.'); return of(null); }))
      .subscribe((value) => { this.alerts.set(value); this.alertsLoading.set(false); });
  }

  toggleAlerts(): void {
    const closing = this.alertsOpen();
    this.alertsOpen.update((open) => !open);
    this.profileOpen.set(false);
    if (this.alertsOpen() && !this.alerts()) this.refreshAlerts();
    if (closing) this.focusAlertTrigger();
  }

  closePanels(): void { this.profileOpen.set(false); this.alertsOpen.set(false); }
  closeAlerts(): void { this.alertsOpen.set(false); this.focusAlertTrigger(); }

  @HostListener('document:keydown.escape')
  closeOnEscape(): void {
    const hadAlertsOpen = this.alertsOpen();
    this.closePanels(); this.mobileOpen.set(false);
    if (hadAlertsOpen) this.focusAlertTrigger();
  }

  @HostListener('document:click', ['$event'])
  closeAlertsOutside(event: MouseEvent): void {
    const target = event.target;
    if (!this.alertsOpen() || !(target instanceof Node)) return;
    const panel = this.host.nativeElement.querySelector('.alert-panel');
    const trigger = this.host.nativeElement.querySelector('.notification-button');
    if (!panel?.contains(target) && !trigger?.contains(target)) this.alertsOpen.set(false);
  }

  private focusAlertTrigger(): void { (this.host.nativeElement.querySelector('.notification-button') as HTMLButtonElement | null)?.focus(); }

  logout(): void {
    this.auth.logout().subscribe(() => void this.router.navigate(['/auth/login']));
  }
}
