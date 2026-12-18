import { MoneyAmountComponent } from '../../shared/money-amount.component';
import { formatMoney, formatQuantity } from '../../shared/display-format';
import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { ActionDialogs } from '../../shared/action-dialog';
import { CommonModule } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { FormBuilder, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { forkJoin } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { isGlobalSuperAdmin } from '../../core/auth/auth.models';
import {
  CatalogueApiService,
  Product,
  ProductConversion,
} from '../catalogue/catalogue-api.service';
import { Customer, CustomerApiService } from '../customers/customer-api.service';
import { Warehouse, WarehouseApiService } from '../warehouses/warehouse-api.service';
import { Dispatch, SalesOrder, SalesOrderApiService } from './sales-order-api.service';
import { quantityWithinLimit, salesLinePreview } from './sales-decimal';
import { humanizeStatus } from '../../shared/humanize-status';

@Component({
  selector: 'app-sales-orders-page',
  standalone: true,
  imports: [MoneyAmountComponent, ContextBackButtonComponent, CommonModule, ReactiveFormsModule, RouterLink],
  templateUrl: './sales-orders-page.component.html',
  styleUrl: './sales-orders-page.component.scss',
})
export class SalesOrdersPageComponent {
  readonly formatMoney = formatMoney;
  readonly formatQuantity = formatQuantity;
  readonly statusLabel = humanizeStatus;
  private readonly dialogs = inject(ActionDialogs);
  private readonly api = inject(SalesOrderApiService);
  private readonly catalogue = inject(CatalogueApiService);
  private readonly customersApi = inject(CustomerApiService);
  private readonly warehousesApi = inject(WarehouseApiService);
  private readonly auth = inject(AuthService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly fb = inject(FormBuilder);
  readonly id = this.route.snapshot.paramMap.get('id');
  readonly mode = this.route.snapshot.routeConfig?.path?.endsWith('/new')
    ? 'new'
    : this.route.snapshot.routeConfig?.path?.endsWith('/dispatch')
      ? 'dispatch'
      : this.id
        ? 'detail'
        : 'list';
  readonly orders = signal<SalesOrder[]>([]);
  readonly order = signal<SalesOrder | null>(null);
  readonly customers = signal<Pick<Customer,'id'|'customerCode'|'legalName'>[]>([]);
  readonly customerNames = signal<Record<string, string>>({});
  readonly customerLookupFailed = signal(false);
  readonly customerSearch = signal('');
  readonly customerLoading = signal(false);
  readonly customerSearchError = signal('');
  readonly customerPage = signal(0);
  readonly customerTotal = signal(0);
  readonly customerLoadedCount = signal(0);
  readonly warehouses = signal<Warehouse[]>([]);
  readonly products = signal<Product[]>([]);
  readonly units = signal<
    { code: string; displayName: string; classification: string; maximumFractionalDigits: number }[]
  >([]);
  readonly loading = signal(false);
  readonly saving = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly page = signal(0);
  readonly total = signal(0);
  readonly filterStatus = signal('');
  readonly filterWarehouse = signal('');
  readonly dispatchResult = signal<Dispatch | null>(null);
  readonly searchLimitation =
    'Use the filters below to review orders by warehouse and status.';
  readonly createForm = this.fb.group({
    customerId: [
      '',
      [Validators.required, Validators.pattern(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i)],
    ],
    warehouseId: ['', Validators.required],
    reason: ['', Validators.required],
    lines: this.fb.array([this.newLine()]),
  });
  readonly actionForm = this.fb.group({
    reason: ['', Validators.required],
    outcome: ['APPROVED' as 'APPROVED' | 'REJECTED'],
    password: [''],
    reference: [''],
  });
  readonly dispatchForm = this.fb.group({
    reason: ['', Validators.required],
    lines: this.fb.array<FormGroup>([]),
  });
  readonly lines = this.createForm.controls.lines;
  readonly dispatchLines = this.dispatchForm.controls.lines;
  readonly mayManage = () =>
    this.auth.currentEmployee()?.globalCapabilities?.includes('SELLING_PRICE_MANAGE') ?? false;
  readonly canLookupCustomers = () =>
    isGlobalSuperAdmin(this.auth.currentEmployee()) ||
    (this.auth.currentEmployee()?.globalCapabilities?.includes('CUSTOMER_MANAGE') ?? false);
  readonly mayDispatch = () =>
    isGlobalSuperAdmin(this.auth.currentEmployee()) ||
    this.auth
      .currentEmployee()
      ?.roles.some((s) => s.role === 'INVENTORY_MANAGER' && !!s.warehouseId) === true;
  readonly mayReview = () => isGlobalSuperAdmin(this.auth.currentEmployee());
  readonly canSeePrice = () =>
    this.auth
      .currentEmployee()
      ?.globalCapabilities?.some(
        (c) => c === 'SELLING_PRICE_READ' || c === 'SELLING_PRICE_MANAGE',
      ) || isGlobalSuperAdmin(this.auth.currentEmployee());
  readonly canReadAll = () =>
    this.auth.currentEmployee()?.globalCapabilities?.includes('SELLING_PRICE_READ') ?? false;
  readonly preview = computed(() =>
    this.lines.controls.map((control) => {
      const v = control.value;
      const config = this.configByProduct.get(v.productId ?? '');
      if (!v.productId || !config?.price || !config.gstRate) return null;
      try {
        return salesLinePreview(
          v.quantity ?? '0',
          config.price,
          v.unitCode === config.baseUnit
            ? '1'
            : (config.conversions.find((c) => c.alternativeUnit === v.unitCode)?.factor ?? '1'),
          v.discountPercent ?? '0',
          config.gstRate,
        );
      } catch {
        return null;
      }
    }),
  );
  readonly configByProduct = new Map<
    string,
    {
      price: string | null;
      gstRate: string | null;
      baseUnit: string;
      conversions: ProductConversion[];
    }
  >();
  readonly selectedAction = signal<'' | 'submit' | 'approve' | 'reject' | 'payment' | 'cancel'>('');
  private created = false;
  private customerNamesLoaded = false;
  private customerSearchTimer: ReturnType<typeof setTimeout> | undefined;
  private customerSearchVersion = 0;
  constructor() {
    if (this.mode === 'new') this.loadLookups();
    if (this.mode === 'list') {
      const employee = this.auth.currentEmployee();
      if (!employee?.globalCapabilities?.includes('SELLING_PRICE_READ')) {
        const scoped = [
          ...new Set(employee?.roles.flatMap((r) => (r.warehouseId ? [r.warehouseId] : [])) ?? []),
        ];
        if (scoped.length) this.filterWarehouse.set(scoped[0]);
      }
      this.loadList();
      this.warehousesApi.listAll().subscribe({
        next: (rows) => this.warehouses.set(rows),
        error: () => this.warehouses.set([]),
      });
    }
    if (this.id && this.mode !== 'new') this.loadOrder();
  }
  private newLine() {
    return this.fb.group({
      productId: ['', Validators.required],
      unitCode: ['', Validators.required],
      quantity: ['1', [Validators.required, Validators.pattern(/^\d+(?:\.\d{1,6})?$/), Validators.min(0.000001)]],
      discountPercent: ['0', [Validators.required, Validators.pattern(/^\d+(?:\.\d+)?$/), Validators.min(0), Validators.max(100)]],
    });
  }
  addLine(): void {
    if (this.lines.length < 20) this.lines.push(this.newLine());
  }
  removeLine(i: number): void {
    if (this.lines.length > 1) this.lines.removeAt(i);
  }
  productChanged(i: number): void {
    const row = this.lines.at(i);
    const productId = row.controls.productId.value;
    if (
      this.lines.controls.some(
        (line, index) => index !== i && line.controls.productId.value === productId,
      )
    ) {
      row.controls.productId.setValue('');
      this.error.set(
        'Each product can appear only once per order. Change the existing product line or choose another product.',
      );
      return;
    }
    const product = this.products().find((p) => p.id === productId);
    if (!product) return;
    this.catalogue.productCommercial(product.id).subscribe({
      next: (c) =>
        this.catalogue.conversions(product.id).subscribe({
          next: (conversions) => {
            this.configByProduct.set(product.id, {
              price: c.standardSellingPrice,
              gstRate: c.gstRate,
              baseUnit: product.baseUnitCode ?? '',
              conversions,
            });
            row.controls.unitCode.setValue(product.baseUnitCode ?? '');
          },
          error: () => this.error.set('Product unit options could not be loaded.'),
        }),
      error: () => this.error.set('Product price and tax configuration could not be loaded.'),
    });
  }
  availableProducts(index: number): Product[] {
    const used = new Set(
      this.lines.controls.flatMap((line, i) =>
        i === index || !line.controls.productId.value ? [] : [line.controls.productId.value!],
      ),
    );
    return this.products().filter((p) => !used.has(p.id));
  }
  private loadLookups(): void {
    forkJoin({
      warehouses: this.warehousesApi.listAll({ lifecycleStatus: 'ACTIVE' }),
      products: this.catalogue.products({ status: 'ACTIVE', page: 0, size: 100 }),
      units: this.catalogue.units(),
    }).subscribe({
      next: (r) => {
        this.warehouses.set(r.warehouses.filter((w) => w.allowNewSalesOrders));
        this.products.set(r.products.items);
        this.units.set(r.units);
      },
      error: (e) =>
        this.error.set(e?.error?.detail ?? 'Order creation lookups could not be loaded.'),
    });
    this.loadCustomerOptions();
  }
  searchCustomers(value: string): void {
    this.customerSearch.set(value);
    if (this.customerSearchTimer) clearTimeout(this.customerSearchTimer);
    this.customerLoading.set(true);
    this.customerSearchVersion++;
    this.customerPage.set(0);
    this.customerTotal.set(0);
    this.customerLoadedCount.set(0);
    this.customerSearchTimer = setTimeout(() => this.loadCustomerOptions(), 250);
  }
  loadCustomerOptions(page = 0, append = false): void {
    if (!this.canLookupCustomers() && !this.mayManage()) return;
    const version = ++this.customerSearchVersion;
    this.customerLoading.set(true);
    this.customerSearchError.set('');
    const search=this.customerSearch().trim();
    const request=this.canLookupCustomers()
      ? this.customersApi.list({search:search||undefined,status:'ACTIVE',page,size:25})
      : this.api.customerOptions(search,page,25);
    request.subscribe({
      next: (result) => {
        if (version !== this.customerSearchVersion) return;
        const selected = this.customers().find((customer) => customer.id === this.createForm.controls.customerId.value);
        const options = append ? [...this.customers(), ...result.content] : [...result.content];
        if (selected && !options.some((customer) => customer.id === selected.id)) options.push(selected);
        this.rememberCustomers(result.content);
        this.customers.set(options);
        this.customerPage.set(page);
        this.customerTotal.set(result.totalElements);
        this.customerLoadedCount.set(append ? this.customerLoadedCount() + result.content.length : result.content.length);
        this.customerLookupFailed.set(false);
        this.customerLoading.set(false);
      },
      error: () => {
        if (version !== this.customerSearchVersion) return;
        this.customerLoading.set(false);
        if (!append && page === 0 && !this.customers().length) this.customerLookupFailed.set(true);
        else this.customerSearchError.set('Customer choices could not be refreshed. Existing choices remain available.');
      },
    });
  }
  loadList(): void {
    this.loading.set(true);
    this.error.set('');
    this.api
      .list({
        page: this.page(),
        size: 20,
        status: this.filterStatus() || undefined,
        warehouseId: this.filterWarehouse() || undefined,
      })
      .subscribe({
        next: (r) => {
          this.orders.set(r.content);
          this.total.set(r.totalElements);
          this.loading.set(false);
          this.loadCustomerNames();
        },
        error: (e) => {
          this.error.set(e?.error?.detail ?? 'Sales orders could not be loaded.');
          this.loading.set(false);
        },
      });
  }
  private loadOrder(): void {
    if (!this.id) return;
    this.loading.set(true);
    this.error.set('');
    this.api.get(this.id).subscribe({
      next: (o) => {
        this.order.set(o);
        this.loading.set(false);
        if (!o.warehouseCode || !o.warehouseName) this.loadWarehouseById(o.warehouseId);
        this.loadCustomerById(o.customerId);
        if (this.mode === 'dispatch') this.prepareDispatch(o);
      },
      error: (e) => {
        this.error.set(e?.error?.detail ?? 'Sales order could not be loaded.');
        this.loading.set(false);
      },
    });
  }
  private prepareDispatch(o: SalesOrder): void {
    this.dispatchLines.clear();
    for (const l of o.lines) {
      const remaining = decimalDifference(l.quantity, l.dispatchedQuantity);
      if (quantityWithinLimit(remaining, remaining))
        this.dispatchLines.push(
          this.fb.group({
            orderLineId: [l.id],
            quantity: [remaining, Validators.required],
            remaining: [remaining],
          }),
        );
    }
  }
  submitCreate(): void {
    if(this.saving())return;
    if (this.createForm.invalid || !this.createForm.value.reason?.trim()) {
      this.error.set('Choose a customer, warehouse, product and unit, then enter valid quantities, discounts and a reason.');
      this.createForm.markAllAsTouched();
      return;
    }
    this.saving.set(true);
    this.error.set('');
    const v = this.createForm.getRawValue();
    this.api
      .create({
        customerId: v.customerId!,
        warehouseId: v.warehouseId!,
        reason: v.reason!.trim(),
        idempotencyKey: crypto.randomUUID(),
        lines: v.lines.map((l) => ({
          productId: l.productId!,
          unitCode: l.unitCode!,
          quantity: l.quantity!,
          discountPercent: l.discountPercent!,
        })),
      })
      .subscribe({
        next: (o) => {
          this.created = true;
          this.saving.set(false);
          void this.router.navigate(['/sales-orders', o.id]);
        },
        error: (e) => {
          this.saving.set(false);
          this.error.set(
            e?.error?.detail ??
              (e?.status === 0
                ? 'The create result is uncertain. Check Sales Orders before attempting another order.'
                : 'Sales order could not be created. Your entries are still here.'),
          );
          if (e?.status === 0) this.createForm.disable();
        },
      });
  }
  openAction(kind: 'submit' | 'approve' | 'reject' | 'payment' | 'cancel'): void {
    this.selectedAction.set(kind);
    this.actionForm.reset({
      reason: '',
      outcome: kind === 'reject' ? 'REJECTED' : 'APPROVED',
      password: '',
      reference: '',
    });
  }
  act(): void {
    const o = this.order();
    const kind = this.selectedAction();
    if (!o || !kind || this.saving()) return;
    const form = this.actionForm;
    if (
      kind === 'payment'
        ? !form.controls.reference.value?.trim() || !form.controls.reason.value?.trim()
        : !form.controls.reason.value?.trim()
    ) {
      form.markAllAsTouched();
      return;
    }
    if ((kind === 'approve' || kind === 'reject') && !form.controls.password.value) {
      form.controls.password.markAsTouched();
      return;
    }
    this.saving.set(true);
    this.error.set('');
    const reason = form.controls.reason.value!.trim();
    const run = () =>
      kind === 'submit'
        ? this.api.submit(o.id, o.version, reason)
        : kind === 'approve' || kind === 'reject'
          ? this.api.decide(o.id, o.version, kind === 'approve' ? 'APPROVED' : 'REJECTED', reason)
          : kind === 'payment'
            ? this.api.clearPayment(o.id, form.controls.reference.value!.trim(), reason)
            : this.api.cancel(o.id, o.version, reason);
    if (kind === 'approve' || kind === 'reject')
      this.warehousesApi.reauthenticate(form.controls.password.value!).subscribe({
        next: () =>
          run().subscribe(
            (x) => this.actionDone(x),
            (e) => this.actionFailed(e),
          ),
        error: (e) => this.actionFailed(e),
      });
    else
      run().subscribe(
        (x) => this.actionDone(x),
        (e) => this.actionFailed(e),
      );
  }
  private actionDone(o: SalesOrder): void {
    this.order.set(o);
    this.notice.set('Sales order updated.');
    this.saving.set(false);
    this.selectedAction.set('');
    this.actionForm.reset({ reason: '', outcome: 'APPROVED', password: '', reference: '' });
  }
  private actionFailed(e: any): void {
    this.error.set(e?.error?.detail ?? 'The sales order action could not be completed.');
    this.saving.set(false);
    if (e?.status === 0) this.loadOrder();
  }
  dispatchLabel(lineId:string){const line=this.order()?.lines.find(item=>item.id===lineId);return line ? line.productName+' / '+line.sku+' ('+line.unitCode+')' : 'Order line';}
  dispatch(): void {
    const o = this.order();
    if (!o || this.saving()) return;
    this.dispatchForm.markAllAsTouched();
    if (!this.dispatchForm.valid || !this.dispatchForm.value.reason?.trim()){this.error.set('Enter a dispatch reason and a quantity for each selected line.');return;}
    const body = this.dispatchForm.getRawValue();
    if (body.lines.some((l) => !quantityWithinLimit(l['quantity'] ?? '', l['remaining'] ?? ''))) {
      this.error.set('Enter a positive quantity no greater than the undispatched amount.');
      return;
    }
    this.saving.set(true);
    this.error.set('');
    this.api
      .dispatch(o.id, {
        idempotencyKey: crypto.randomUUID(),
        reason: body.reason!.trim(),
        lines: body.lines.map((l) => ({
          orderLineId: l['orderLineId']!,
          quantity: l['quantity']!,
        })),
      })
      .subscribe({
        next: (d) => {
          this.dispatchResult.set(d);
          this.saving.set(false);
          this.created = true;
          this.loadOrder();
        },
        error: (e) => {
          this.error.set(
            e?.error?.detail ??
              (e?.status === 0
                ? 'Dispatch result is uncertain. The order has been refreshed; do not create a new dispatch until its status is reviewed.'
                : 'Dispatch could not be completed.'),
          );
          this.saving.set(false);
          if (e?.status === 0) this.dispatchForm.disable();
        },
      });
  }
  canDeactivate(): boolean | Promise<boolean> {
    return (
      this.created ||
      (!this.createForm.dirty && !this.dispatchForm.dirty) ||
      this.dialogs.discard('Discard unsaved sales order changes?')
    );
  }
  remaining(l: { quantity: string | number; dispatchedQuantity: string | number }): string {
    return decimalDifference(l.quantity, l.dispatchedQuantity);
  }
  warehouseLabel(order: SalesOrder): string {
    if (order.warehouseCode && order.warehouseName) {
      return `${order.warehouseCode} · ${order.warehouseName}`;
    }
    const id = order.warehouseId;
    const warehouse = this.warehouses().find((w) => w.id === id);
    return warehouse ? `${warehouse.warehouseCode} · ${warehouse.name}` : 'Warehouse details unavailable';
  }
  customerLabel(id: string): string {
    if (this.customerNames()[id]) return this.customerNames()[id];
    return this.canLookupCustomers() ? 'Customer details unavailable' : 'Customer information restricted';
  }
  private loadWarehouseById(id: string): void {
    if (this.warehouses().some((warehouse) => warehouse.id === id)) return;
    this.warehousesApi.get(id).subscribe({
      next: (warehouse) => this.warehouses.update((rows) => [...rows, warehouse]),
      error: () => undefined,
    });
  }
  private loadCustomerNames(): void {
    if (!this.canLookupCustomers() || this.customerNamesLoaded) return;
    this.customerNamesLoaded = true;
    this.customersApi.list({ page: 0, size: 100 }).subscribe({
      next: (r) => this.rememberCustomers(r.content, false),
      error: () => undefined,
    });
  }
  private loadCustomerById(id: string): void {
    if (!this.canLookupCustomers() || this.customerNames()[id]) return;
    this.customersApi.get(id).subscribe({
      next: (customer) => this.rememberCustomers([customer], false),
      error: () => undefined,
    });
  }
  private rememberCustomers(rows: Pick<Customer,'id'|'customerCode'|'legalName'>[], options = false): void {
    const names = { ...this.customerNames() };
    for (const customer of rows) {
      names[customer.id] = `${customer.customerCode} · ${customer.legalName}`;
    }
    this.customerNames.set(names);
    if (options) this.customers.set(rows);
  }
}
function decimalDifference(a: string | number, b: string | number): string {
  const parse = (value: string | number) => {
    const [w, f = ''] = String(value).split('.');
    return { n: BigInt(w + f), d: f.length };
  };
  const x = parse(a),
    y = parse(b),
    scale = Math.max(x.d, y.d),
    n = x.n * 10n ** BigInt(scale - x.d) - y.n * 10n ** BigInt(scale - y.d);
  const s = n.toString().padStart(scale + 1, '0');
  if (!scale) return s;
  const fraction = s.slice(-scale).replace(/0+$/, '');
  return fraction ? `${s.slice(0, -scale)}.${fraction}` : s.slice(0, -scale);
}
