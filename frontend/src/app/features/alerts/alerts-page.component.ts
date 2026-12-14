import { humanizeStatus } from '../../shared/humanize-status';
import { formatAlertDetail } from '../../shared/display-format';
import { Component, DestroyRef, HostListener, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { DatePipe } from '@angular/common';
import { catchError, EMPTY, mergeMap, of, Subscription } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { authorizedWarehouseIds, inventoryWarehouseIds, isGlobalSuperAdmin } from '../../core/auth/auth.models';
import { DashboardApiService } from '../dashboard/dashboard-api.service';
import { AlertPage } from '../dashboard/dashboard.models';
import { Warehouse, WarehouseApiService } from '../warehouses/warehouse-api.service';
import { InventoryApiService, Product } from '../inventory/inventory-api.service';
import { resolveEntities } from '../../shared/entity-resolution';
import { RouterLink } from '@angular/router';

type OperationalAlert = AlertPage['content'][number];

@Component({ selector: 'app-alerts-page', imports: [DatePipe, RouterLink], templateUrl: './alerts-page.component.html', styleUrl: './alerts-page.component.scss' })
export class AlertsPageComponent {
  private readonly api = inject(DashboardApiService);
  private readonly auth = inject(AuthService);
  private readonly warehouseApi = inject(WarehouseApiService);
  private readonly inventoryApi = inject(InventoryApiService);
  readonly employee = this.auth.currentEmployee;
  readonly warehouseIds = computed(() => authorizedWarehouseIds(this.employee()));
  readonly globalScope = computed(() => isGlobalSuperAdmin(this.employee()));
  readonly warehouseId = signal('');
  readonly page = signal<AlertPage | null>(null);
  readonly loading = signal(false);
  readonly error = signal('');
  readonly query = signal('');
  readonly type = signal('ALL');
  readonly selected = signal<OperationalAlert | null>(null);
  readonly warehouses = signal<Warehouse[]>([]);
  readonly products = signal<Record<string, Product>>({});
  readonly productByMapping = signal<Record<string, string>>({});
  private detailTrigger: HTMLElement | null = null;
  private productResolutionVersion = 0;
  private productResolutionSubscription?: Subscription;
  private readonly destroyRef = inject(DestroyRef);
  readonly filtered = computed(() => (this.page()?.content ?? []).filter((alert) => {
    const query = this.query().trim().toLocaleLowerCase();
    return (this.type() === 'ALL' || alert.type === this.type())
      && (!query || `${alert.title} ${alert.detail} ${alert.resourceId}`.toLocaleLowerCase().includes(query));
  }));
  readonly types = computed(() => [...new Set((this.page()?.content ?? []).map((alert) => alert.type))].sort());

  constructor() {
    if (this.warehouseIds().length === 1) this.warehouseId.set(this.warehouseIds()[0]);
    this.warehouseApi.listAll().subscribe(rows => this.warehouses.set(rows.filter(w => this.globalScope() || this.warehouseIds().includes(w.id))));
    if (this.globalScope() || this.warehouseId()) this.load(0);
  }

  load(page = 0): void {
    this.loading.set(true);
    this.error.set('');
    if (!this.globalScope() && !this.warehouseId()) { this.loading.set(false); return; }
    this.api.alerts(page, 25, this.warehouseId() || undefined).pipe(catchError(() => {
      this.error.set('Alerts could not be loaded. Check your connection and try again.');
      return of(null);
    })).subscribe((result) => { this.loading.set(false); if (result) { this.page.set(result); this.resolveAlertProducts(result.content); } });
  }

  open(alert: OperationalAlert, trigger: HTMLElement): void { this.detailTrigger = trigger; this.selected.set(alert); }
  close(): void { this.selected.set(null); this.detailTrigger?.focus(); this.detailTrigger = null; }
  @HostListener('document:keydown.escape') closeOnEscape(): void { if (this.selected()) this.close(); }
  icon(type: string): string {
    if (type === 'OUT_OF_STOCK') return 'error';
    if (type === 'LOW_STOCK') return 'warning';
    if (type === 'OVERDUE_PURCHASE_ORDER') return 'schedule';
    return 'pending_actions';
  }
  readonly typeLabel = humanizeStatus;
  alertTitle(value: string): string { return value.replaceAll('_', ' ').replace(/\bpartially received\b/gi, 'partially received'); }
  warehouseName(id: string): string {
    const warehouse = this.warehouses().find(item => item.id === id);
    return warehouse ? `${warehouse.warehouseCode} · ${warehouse.name}` : 'Warehouse details unavailable';
  }
  warehouseLabel(id: string): string {
    return this.warehouseName(id);
  }
  businessReference(id: string): string { return `Record ${id.slice(0, 8)}`; }
  alertDetail(alert: OperationalAlert): string {
    if (alert.type !== 'LOW_STOCK' && alert.type !== 'OUT_OF_STOCK') return formatAlertDetail(alert);
    const productId = this.productByMapping()[alert.resourceId];
    const unit = productId ? this.products()[productId]?.baseUnitCode : undefined;
    return `${formatAlertDetail(alert)}${unit ? ` ${unit}` : ''}`;
  }
  sourceRoute(alert: OperationalAlert): unknown[] | null {
    const employee = this.employee();
    const global = isGlobalSuperAdmin(employee);
    const warehouseAllowed = global || this.warehouseIds().includes(alert.warehouseId);
    const roles = employee?.roles.map(scope => scope.role) ?? [];
    if ((alert.type === 'LOW_STOCK' || alert.type === 'OUT_OF_STOCK') && warehouseAllowed && (global || inventoryWarehouseIds(employee).includes(alert.warehouseId))) return ['/inventory', alert.resourceId];
    if (alert.type === 'OVERDUE_PURCHASE_ORDER' && global) return ['/purchase-orders', alert.resourceId];
    if (alert.type === 'PENDING_TRANSFER' && warehouseAllowed && (global || inventoryWarehouseIds(employee).includes(alert.warehouseId))) return ['/warehouse-transfers', alert.resourceId];
    if (alert.title.startsWith('Opening stock request') && warehouseAllowed && (global || inventoryWarehouseIds(employee).includes(alert.warehouseId))) return ['/stock-adjustments', alert.resourceId];
    if (alert.title.startsWith('Stock adjustment') && warehouseAllowed && (global || inventoryWarehouseIds(employee).includes(alert.warehouseId))) return ['/stock-adjustments', alert.resourceId];
    if (alert.title.startsWith('Sales order ') && (global || employee?.globalCapabilities?.includes('SELLING_PRICE_READ') || roles.some(role => ['SALES_MANAGER', 'INVENTORY_MANAGER', 'PROCUREMENT_MANAGER', 'WAREHOUSE_STAFF', 'AUDITOR'].includes(role)))) return ['/sales-orders', alert.resourceId];
    return null;
  }
  private resolveAlertProducts(alerts: OperationalAlert[]): void {
    this.productResolutionSubscription?.unsubscribe();
    const version = ++this.productResolutionVersion;
    this.productByMapping.set({});
    this.products.set({});
    const mappings = alerts.filter(alert => alert.type === 'LOW_STOCK' || alert.type === 'OUT_OF_STOCK');
    const mappingIds = [...new Set(mappings.map(alert => alert.resourceId).filter(Boolean))];
    if (!mappingIds.length) {
      return;
    }
    this.productResolutionSubscription = resolveEntities(mappingIds, id => this.inventoryApi.mapping(id), mapping => mapping.id)
      .pipe(mergeMap(mappingResult => {
        if (version !== this.productResolutionVersion || !mappingResult.entity) return EMPTY;
        const mapping = mappingResult.entity;
        this.productByMapping.update(current => ({ ...current, [mapping.id]: mapping.productId }));
        return resolveEntities([mapping.productId], id => this.inventoryApi.product(id), product => product.id)
          .pipe(mergeMap(productResult => {
            if (version === this.productResolutionVersion && productResult.entity) {
              this.products.update(current => ({ ...current, [productResult.id]: productResult.entity }));
            }
            return EMPTY;
          }));
      }, 6), takeUntilDestroyed(this.destroyRef))
      .subscribe();
  }


}
