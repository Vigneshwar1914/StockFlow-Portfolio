import { MoneyAmountComponent } from '../../shared/money-amount.component';
import { humanizeStatus } from '../../shared/humanize-status';
import { formatMoney, formatQuantity, formatUnitCost } from '../../shared/display-format';
import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { Component, computed, inject, signal } from '@angular/core';
import { catchError, finalize, of } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { authorizedWarehouseIds, canReadInventoryCosts, isGlobalSuperAdmin } from '../../core/auth/auth.models';
import { ReportDownload, ReportFilters, ReportPage, ReportsApiService } from './reports-api.service';
import { CatalogueApiService, Product } from '../catalogue/catalogue-api.service';
import { Warehouse, WarehouseApiService } from '../warehouses/warehouse-api.service';

interface ReportDefinition { id: string; name: string; category: string; description: string; formats: ('pdf'|'xlsx')[]; cost?: boolean; sales?: boolean }

const REPORTS: ReportDefinition[] = [
  { id: 'inventory-stock', name: 'Inventory Stock Report', category: 'Inventory', description: 'Stock quantities by product and warehouse.', formats: ['pdf', 'xlsx'] },
  { id: 'inventory-valuation', name: 'Inventory Valuation Report', category: 'Inventory', description: 'Physical quantities and carrying values by warehouse.', formats: ['pdf', 'xlsx'], cost: true },
  { id: 'low-stock', name: 'Low Stock Report', category: 'Inventory', description: 'Products at or below their configured low stock threshold.', formats: ['pdf', 'xlsx'] },
  { id: 'stock-movements', name: 'Stock Movement Report', category: 'Inventory', description: 'Recorded stock movements with quantities and reasons.', formats: ['pdf', 'xlsx'] },
  { id: 'purchases', name: 'Purchase Report', category: 'Procurement', description: 'Purchase orders, suppliers, status and order totals.', formats: ['pdf', 'xlsx'], cost: true },
  { id: 'sales', name: 'Sales Report', category: 'Sales', description: 'Sales orders, customers, status and order totals.', formats: ['pdf', 'xlsx'], sales: true },
  { id: 'warehouse-transfers', name: 'Warehouse Transfer Report', category: 'Operations', description: 'Transfer records, source and destination warehouses, and status.', formats: ['pdf', 'xlsx'] },
  { id: 'stock-adjustments', name: 'Stock Adjustment Report', category: 'Operations', description: 'Adjustment records, quantity changes and reasons.', formats: ['pdf', 'xlsx'] },
];

@Component({ host: { '(document:click)': 'closeProductList($event)', '(document:focusin)': 'closeProductList($event)' }, selector: 'app-reports-page', imports: [MoneyAmountComponent, ContextBackButtonComponent], templateUrl: './reports-page.component.html', styleUrl: './reports-page.component.scss' })
export class ReportsPageComponent {
  readonly humanizeStatus = humanizeStatus;
  private readonly auth = inject(AuthService);
  private readonly api = inject(ReportsApiService);
  private readonly catalogue = inject(CatalogueApiService);
  private readonly warehouseApi = inject(WarehouseApiService);
  readonly employee = this.auth.currentEmployee;
  readonly reports = computed(() => REPORTS.filter((report) => (!report.cost || canReadInventoryCosts(this.employee()))
    && (!report.sales || isGlobalSuperAdmin(this.employee()) || this.employee()?.globalCapabilities?.includes('SELLING_PRICE_READ'))));
  readonly categories = computed(() => [...new Set(this.reports().map((report) => report.category))]);
  readonly search = signal('');
  readonly category = signal('ALL');
  readonly selected = signal<ReportDefinition | null>(null);
  readonly warehouseIds = computed(() => isGlobalSuperAdmin(this.employee()) ? [] : authorizedWarehouseIds(this.employee()));
  readonly canConfigureReports = computed(() => isGlobalSuperAdmin(this.employee()) || this.warehouseIds().length > 0);
  readonly warehouseId = signal('');
  readonly warehouses = signal<Warehouse[]>([]);
  warehouseLabel(id: string): string { const warehouse=this.warehouses().find(row=>row.id===id);return warehouse?`${warehouse.warehouseCode} · ${warehouse.name}`:'Selected warehouse'; }
  readonly productOptions = signal<Product[]>([]);
  readonly productSearch = signal('');
  readonly productLoading = signal(false);
  readonly productError = signal('');
  readonly productPage = signal(0);
  readonly productTotal = signal(0);
  private productSearchTimer: ReturnType<typeof setTimeout> | undefined;
  private productSearchVersion = 0;
  private filterOptionsLoaded = false;
  readonly productId = signal('');
  readonly from = signal('');
  readonly to = signal('');
  readonly status = signal('');
  readonly productListOpen = signal(false);
  readonly activeProductIndex = signal(-1);
  readonly statusChoices = computed(() => {
    switch (this.selected()?.id) {
      case 'inventory-stock': case 'low-stock': return ['ENABLED', 'RESTRICTED', 'DISABLED'];
      case 'inventory-valuation': return ['VALUED', 'UNVALUED'];
      case 'stock-movements': return ['OPENING_STOCK', 'RECEIPT', 'ISSUE', 'BUCKET_TRANSFER', 'ADJUSTMENT', 'REVERSAL'];
      case 'purchases': return ['DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED', 'PARTIALLY_RECEIVED', 'RECEIVED', 'CANCELLED'];
      case 'sales': return ['DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED', 'AWAITING_PAYMENT', 'CONFIRMED', 'PARTIALLY_DISPATCHED', 'DISPATCHED', 'CANCELLED', 'PARTIALLY_CANCELLED'];
      case 'warehouse-transfers': return ['DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'IN_TRANSIT', 'PARTIALLY_RECEIVED', 'RECEIVED', 'REJECTED', 'CANCELLED', 'PARTIALLY_CANCELLED'];
      case 'stock-adjustments': return ['PENDING', 'APPROVED', 'REJECTED'];
      default: return [];
    }
  });
  private readonly previewData = signal<ReportPage|null>(null);
  private readonly previewFilters = signal('');
  private readonly filterKey = computed(()=>JSON.stringify([this.selected()?.id,this.filters()]));
  readonly result = computed(()=>this.previewFilters()===this.filterKey()?this.previewData():null);
  readonly busy = signal(false);
  readonly previewError = signal('');
  readonly exportError = signal('');
  readonly exportFormat = signal<'pdf'|'xlsx'|''>('');
  readonly exportConfirmation = signal(false);
  readonly exportMessage = signal('');
  readonly filteredReports = computed(() => this.reports().filter((report) => (this.category() === 'ALL' || report.category === this.category())
    && `${report.name} ${report.description} ${report.category}`.toLocaleLowerCase().includes(this.search().trim().toLocaleLowerCase())));
  readonly filtersReady = computed(() => isGlobalSuperAdmin(this.employee()) || !!this.warehouseId());
  visibleHeaders(headers:string[]):string[] { return headers.includes('sku')?headers.filter(header=>header!=='product_id'):headers; }
  dateBasis():string { const id=this.selected()?.id; return id && ['inventory-stock','low-stock','inventory-valuation'].includes(id)?'Warehouse mapping created':id==='stock-movements'?'Movement date':'Created'; }
  readonly validRange = computed(() => !this.from() || !this.to() || this.from() <= this.to());
  isOrganizationAdmin(): boolean { return isGlobalSuperAdmin(this.employee()); }

  open(report: ReportDefinition): void {
    this.selected.set(report);
    this.previewData.set(null); this.previewError.set(''); this.exportError.set(''); this.exportMessage.set(''); this.exportConfirmation.set(false);
    this.warehouseId.set(this.warehouseIds().length === 1 ? this.warehouseIds()[0] : '');
    this.productId.set(''); this.from.set(''); this.to.set(''); this.status.set('');
    this.productSearch.set('');
    if (!this.filterOptionsLoaded) {
      this.filterOptionsLoaded = true;
      const employee = this.employee();
      this.warehouseApi.listAll({ lifecycleStatus: 'ACTIVE' }).subscribe({
        next: (rows) => this.warehouses.set(rows.filter((warehouse) => isGlobalSuperAdmin(employee) || this.warehouseIds().includes(warehouse.id))),
        error: () => { this.filterOptionsLoaded=false; this.previewError.set("Warehouse choices could not be loaded. Reopen the report to retry."); },
      });
      this.productLoading.set(true);
      this.catalogue.products({ status: 'ACTIVE', page: 0, size: 25 }).subscribe({
        next: (page) => { this.productOptions.set(page.items); this.productPage.set(0); this.productTotal.set(page.total); this.productLoading.set(false); },
        error: () => { this.productOptions.set([]); this.productError.set('Products could not be loaded. Search again to retry.'); this.productLoading.set(false); },
      });
    } else this.searchProducts('', false);
    this.productListOpen.set(false);
    this.activeProductIndex.set(-1);
  }
  back(): void { this.selected.set(null); this.previewData.set(null); this.previewError.set(''); this.exportError.set(''); this.exportConfirmation.set(false); }
  recordRange(data: ReportPage): string {
    const first = data.totalElements === 0 ? 0 : data.page * data.size + 1;
    const last = Math.min((data.page + 1) * data.size, data.totalElements);
    return `Showing ${first}–${last} of ${data.totalElements} records`;
  }
  preview(page = 0): void {
    const report = this.selected();
    if (!report || this.busy() || !this.filtersReady() || !this.validRange()) return;
    const key=this.filterKey();
    this.busy.set(true); this.previewError.set(''); this.exportError.set(''); this.exportConfirmation.set(false);
    this.api.preview(report.id, this.filters(page)).pipe(
      catchError(() => { this.previewError.set('Preview could not be loaded. Review your filters and try again.'); return of(null); }),
      finalize(() => this.busy.set(false)),
    ).subscribe((result) => { if(result && this.filterKey()===key){this.previewFilters.set(key);this.previewData.set(result);} });
  }
  configureExport(format: 'pdf'|'xlsx'): void { this.exportFormat.set(format); this.exportConfirmation.set(true); this.exportMessage.set(''); }
  cancelExport(): void { this.exportConfirmation.set(false); this.exportFormat.set(''); }
  exportReport(): void {
    const report = this.selected(); const format = this.exportFormat();
    if (!report || !format || !this.result() || !this.filtersReady() || !this.validRange() || this.busy()) return;
    this.busy.set(true); this.previewError.set(''); this.exportError.set(''); this.exportMessage.set('');
    this.api.export(report.id, this.filters(), format).pipe(
      catchError((failure: unknown) => {
        const status = (failure as { status?: number }).status;
        this.exportError.set(status === 400
          ? 'The server rejected this export. Review the filters and keep the matching results within the 1,000-row limit, then retry.'
          : status === 403
            ? 'Your access changed before the export completed. Refresh your session or ask an administrator to review your report access.'
            : 'The export could not be delivered. Check your connection and try again.');
        return of(null);
      }),
      finalize(() => this.busy.set(false)),
    ).subscribe((download) => { if (download) this.deliver(download); });
  }
  clearFilters(): void { this.productId.set(''); this.productSearch.set(''); this.productListOpen.set(false); this.from.set(''); this.to.set(''); this.status.set(''); }
  selectProduct(id: string): void { this.productId.set(id); this.productSearch.set(id ? this.productLabel(id) : ''); this.productListOpen.set(false); this.activeProductIndex.set(-1); }
  clearProduct(): void { this.productId.set(''); this.productSearch.set(''); this.searchProducts('', false); }
  closeProductList(event: Event): void {
    if (!(event.target instanceof Element) || !event.target.closest('.report-product-field')) {
      this.productListOpen.set(false);
      this.activeProductIndex.set(-1);
    }
  }

  productPickerKey(event: KeyboardEvent): void {
    const count = this.productOptions().length;
    if (event.key === 'Escape') { this.productListOpen.set(false); this.activeProductIndex.set(-1); }
    else if (event.key === 'ArrowDown' && count) { event.preventDefault(); this.productListOpen.set(true); this.activeProductIndex.update(index => Math.min(count - 1, index + 1)); }
    else if (event.key === 'ArrowUp' && count) { event.preventDefault(); this.productListOpen.set(true); this.activeProductIndex.update(index => Math.max(0, index - 1)); }
    else if (event.key === 'Enter' && this.productListOpen() && this.activeProductIndex() >= 0) { event.preventDefault(); const product = this.productOptions()[this.activeProductIndex()]; if (product) this.selectProduct(product.id); }
  }
  productLabel(id: string): string { const product = this.productOptions().find(item => item.id === id); return product ? `${product.name} · ${product.sku}` : ''; }
  columnLabel(header: string): string {
    const labels: Record<string, string> = { id: 'Record reference', product_id: 'Product reference', product_name: 'Product', unit_code: 'Unit', warehouse: 'Warehouse', source_warehouse: 'From warehouse', destination_warehouse: 'To warehouse', occurred_at: 'Recorded', created_at: 'Created', expected_delivery_date: 'Expected delivery', order_total: 'Order total', carrying_value: 'Inventory value', carrying_value_delta: 'Value change', sellable_quantity: 'Sellable quantity', damaged_quantity: 'Damaged quantity', quarantined_quantity: 'Quarantined quantity', physical_quantity: 'Physical on hand', low_stock_threshold: 'Low stock threshold', reorder_threshold: 'Reorder threshold', movement_type: 'Movement type', valuation_status: 'Valuation status', unit_cost: 'Unit cost' };
    return labels[header] ?? header.replaceAll('_', ' ').replace(/\b\w/g, (letter) => letter.toUpperCase());
  }
  displayValue(header: string, value: string | number | null | undefined): string {
    if (value == null || value === '') return '—';
    const text = String(value);
    if (this.isIdentifier(header)) return 'Record ' + text.slice(0, 8);
    if (header === 'status' || header.endsWith('_status') || header === 'movement_type') return humanizeStatus(text);
    if (header === 'unit_cost') return formatUnitCost(value);
    if (this.isMoneyColumn(header)) return formatMoney(value);
    if (/_(quantity|threshold|delta)$/.test(header)) return formatQuantity(value);
    return text;
  }
  isMoneyColumn(header: string): boolean {
    return ['unit_cost', 'order_total', 'carrying_value', 'carrying_value_delta'].includes(header);
  }
  isIdentifier(header: string): boolean { return header === 'id' || header.endsWith('_id'); }
  searchProducts(value: string, open = true): void {
    this.productSearch.set(value);
    this.productId.set('');
    this.productListOpen.set(open);
    this.activeProductIndex.set(-1);
    if (this.productSearchTimer) clearTimeout(this.productSearchTimer);
    const version = ++this.productSearchVersion;
    this.productLoading.set(true);
    this.productError.set('');
    this.productPage.set(0);
    this.productTotal.set(0);
    this.productSearchTimer = setTimeout(() => this.catalogue.products({ search: value.trim() || undefined, status: 'ACTIVE', page: 0, size: 25 }).subscribe({
      next: (page) => { if (version !== this.productSearchVersion) return; const selected = this.productOptions().find(product => product.id === this.productId()); const items = [...page.items.filter(product => product.id !== selected?.id), ...(selected ? [selected] : [])]; this.productOptions.set(items); this.productPage.set(0); this.productTotal.set(page.total); this.productLoading.set(false); },
      error: () => { if (version === this.productSearchVersion) { const selected = this.productOptions().find(product => product.id === this.productId()); this.productOptions.set(selected ? [selected] : []); this.productError.set('Products could not be searched. Retry the search.'); this.productLoading.set(false); } },
    }), 250);
  }
  loadMoreProducts(): void {
    if (this.productLoading() || (this.productPage() + 1) * 25 >= this.productTotal()) return;
    const pageNumber = this.productPage() + 1;
    const version = ++this.productSearchVersion;
    this.productLoading.set(true);
    this.productError.set('');
    this.catalogue.products({ search: this.productSearch().trim() || undefined, status: 'ACTIVE', page: pageNumber, size: 25 }).subscribe({
      next: (page) => {
        if (version !== this.productSearchVersion) return;
        const selected = this.productOptions().find(product => product.id === this.productId());
        const items = [...this.productOptions(), ...page.items.filter(product => !this.productOptions().some(existing => existing.id === product.id))];
        if (selected && !items.some(product => product.id === selected.id)) items.push(selected);
        this.productOptions.set(items); this.productPage.set(pageNumber); this.productTotal.set(page.total); this.productLoading.set(false);
      },
      error: () => { if (version === this.productSearchVersion) { this.productError.set('More products could not be loaded. Retry to continue.'); this.productLoading.set(false); } },
    });
  }
  private filters(page = 0): ReportFilters { return { warehouseId: this.warehouseId() || undefined, productId: this.productId() || undefined, from: this.from() || undefined, to: this.to() || undefined, status: this.status() || undefined, page, size: 25 }; }
  private deliver(download: ReportDownload): void {
    if (!['application/pdf', 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'].includes(download.contentType.split(';')[0].trim().toLowerCase())) {
      this.exportError.set('The server returned an unsupported file type. No download was started.'); return;
    }
    const safeName = download.filename.replace(/[^a-zA-Z0-9._-]/g, '_').replace(/^\.+/, '') || `report.${this.exportFormat()}`;
    const url = URL.createObjectURL(download.blob);
    const anchor = document.createElement('a'); anchor.href = url; anchor.download = safeName; anchor.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    this.exportMessage.set(`Download initiated: ${safeName}`); this.exportConfirmation.set(false); this.exportFormat.set('');
  }
}
