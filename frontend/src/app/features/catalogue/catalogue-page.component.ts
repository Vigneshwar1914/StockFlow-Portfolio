import { MoneyAmountComponent } from '../../shared/money-amount.component';
import { formatMoney, formatPercent } from '../../shared/display-format';
import { humanizeStatus } from '../../shared/humanize-status';
import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { ActionDialogs } from '../../shared/action-dialog';
import { Component, HostListener, OnInit, computed, inject, signal } from '@angular/core';
import { A11yModule } from '@angular/cdk/a11y';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { catchError, concatMap, finalize, forkJoin, map, Observable, of, tap } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { ToastService } from '../../core/ui/toast.service';
import { CatalogueApiService, Category, CategoryNode, CategoryStatus, Product, ProductCommercial, ProductStatus, UnitOfMeasure } from './catalogue-api.service';

@Component({
  selector: 'app-catalogue-page',
  imports: [MoneyAmountComponent, ContextBackButtonComponent, A11yModule, ReactiveFormsModule, RouterLink],
  templateUrl: './catalogue-page.component.html',
  styleUrl: './catalogue-page.component.scss',
})
export class CataloguePageComponent implements OnInit {
  readonly formatMoney = formatMoney;
  readonly formatPercent = formatPercent;
  private readonly dialogs = inject(ActionDialogs);
  private readonly api = inject(CatalogueApiService);
  private readonly fb = inject(FormBuilder);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  readonly mode = signal('products');
  readonly products = signal<Product[]>([]);
  readonly categories = signal<Category[]>([]);
  readonly tree = signal<CategoryNode[]>([]);
  readonly units = signal<UnitOfMeasure[]>([]);
  readonly categoryOptions = computed(() => this.flattenCategories(this.tree()).filter((node) => node.status === 'ACTIVE'));
  readonly reparentTarget = signal<Category | null>(null);
  readonly reparentForm = this.fb.nonNullable.group({ parentId: [''], reason: ['', [Validators.required, Validators.maxLength(2000)]] });
  readonly reparentOptions = computed(() => {
    const target = this.reparentTarget();
    if (!target) return [];
    const excluded = new Set([target.id, ...this.descendantIds(target.id, this.tree())]);
    const parents = target.status === 'ACTIVE' ? this.categoryOptions() : this.flattenCategories(this.tree());
    return parents.filter((node) => !excluded.has(node.id));
  });
  readonly selectedProduct = signal<Product | null>(null);
  readonly commercial = signal<ProductCommercial | null>(null);
  readonly selectedCategory = signal<Category | null>(null);
  readonly total = signal(0);
  readonly page = signal(0);
  readonly pageSize = signal(5);
  readonly search = signal('');
  readonly statusFilter = signal('');
  readonly categoryFilter = signal('');
  readonly loading = signal(true);
  readonly saving = signal(false);
  readonly error = signal('');
  readonly lifecycleTarget = signal<Product | Category | null>(null);
  readonly lifecycleChoice = signal('');
  readonly lifecycleReason = this.fb.nonNullable.control('');
  readonly isAdmin = computed(() => this.auth.currentEmployee()?.roles.some((scope) => scope.warehouseId === null && ['SUPER_ADMIN', 'INVENTORY_MANAGER'].includes(scope.role)) ?? false);
  readonly canReadCommercial = computed(() => this.auth.currentEmployee()?.roles.some((scope) => scope.warehouseId === null && ['SUPER_ADMIN', 'INVENTORY_MANAGER', 'PROCUREMENT_MANAGER', 'SALES_MANAGER', 'AUDITOR'].includes(scope.role)) ?? false);
  readonly canReadSellingPrice = computed(() => this.auth.currentEmployee()?.roles.some((scope) => scope.warehouseId === null && ['SUPER_ADMIN', 'INVENTORY_MANAGER', 'SALES_MANAGER', 'AUDITOR'].includes(scope.role)) ?? false);
  readonly canReadPurchaseCost = computed(() => this.auth.currentEmployee()?.roles.some((scope) => scope.warehouseId === null && ['SUPER_ADMIN', 'INVENTORY_MANAGER', 'PROCUREMENT_MANAGER', 'AUDITOR'].includes(scope.role)) ?? false);
  readonly canManageSellingPrice = computed(() => this.auth.currentEmployee()?.roles.some((scope) => scope.warehouseId === null && ['SUPER_ADMIN', 'SALES_MANAGER'].includes(scope.role)) ?? false);
  readonly canManagePurchaseCost = computed(() => this.auth.currentEmployee()?.roles.some((scope) => scope.warehouseId === null && ['SUPER_ADMIN', 'PROCUREMENT_MANAGER'].includes(scope.role)) ?? false);
  readonly isSuperAdmin = computed(() => this.auth.currentEmployee()?.roles.some((scope) => scope.role === 'SUPER_ADMIN' && scope.warehouseId === null) ?? false);
  readonly canEditProductCommercial = computed(() => this.canManageSellingPrice() || this.canManagePurchaseCost());
  readonly productForm = this.fb.nonNullable.group({ sku: [''], name: ['', [Validators.required, Validators.maxLength(200)]], categoryId: [''], baseUnitCode: ['', Validators.maxLength(10)], description: ['', Validators.maxLength(2000)], brand: ['', Validators.maxLength(120)], manufacturer: ['', Validators.maxLength(120)], modelNumber: ['', Validators.maxLength(120)], sellingPrice: ['', Validators.pattern(/^\d{1,13}(?:\.\d{1,6})?$/)], sellingPriceReason: [''], purchaseCost: ['', Validators.pattern(/^\d{1,13}(?:\.\d{1,6})?$/)], purchaseCostReason: [''], taxTreatment: ['UNCONFIGURED'], gstRate: ['', Validators.pattern(/^\d{1,3}(?:\.\d{1,4})?$/)], hsn: ['', Validators.pattern(/^(?:\d{4}|\d{6}|\d{8})?$/)], taxReason: [''] });
  readonly categoryForm = this.fb.nonNullable.group({ code: ['', [Validators.required, Validators.pattern(/^[A-Za-z0-9_-]{1,50}$/)]], name: ['', [Validators.required, Validators.maxLength(120)]], description: ['', Validators.maxLength(1000)], parentId: [''] });
  readonly title = computed(() => (({ products: 'Products', categories: 'Categories', 'product-new': 'Add product', 'product-edit': 'Edit product', 'product-detail': 'Product details', 'category-new': 'Add category', 'category-edit': 'Edit category' }) as Record<string, string>)[this.mode()] ?? 'Products');

  ngOnInit(): void {
    this.resolveMode();
    const id = this.route.snapshot.paramMap.get('id');
    if (id) this.loadRecord(id);
  }

  resolveMode(): void {
    const segments = this.router.url.split('?')[0].split('/').filter(Boolean);
    const section = segments[0] ?? 'products';
    const isCategory = section === 'categories';
    const id = segments[1];
    const action = segments[2];
    this.mode.set(isCategory ? (id === 'new' ? 'category-new' : id ? 'category-edit' : 'categories') : (id === 'new' ? 'product-new' : id && action === 'edit' ? 'product-edit' : id ? 'product-detail' : 'products'));
    if (this.mode() === 'products' || this.mode() === 'categories') this.loadList();
    if (this.mode() === 'product-new') { this.loadTree(); this.loadUnits(); }
  }

  loadList(): void {
    this.loading.set(true); this.error.set('');
    const pageSize = this.isMobile() ? 5 : 25;
    this.pageSize.set(pageSize);
    if (this.mode() === 'products') {
      this.api.products({ search: this.search(), categoryId: this.categoryFilter() || undefined, status: this.statusFilter() as ProductStatus || undefined, page: this.page(), size: pageSize }).pipe(finalize(() => this.loading.set(false))).subscribe({ next: (result) => { this.products.set(result.items); this.total.set(result.total); }, error: (failure: unknown) => this.error.set(this.errorMessage(failure)) });
      this.api.categories({ page: 0, size: 100 }).subscribe({ next: (result) => this.categories.set(result.items), error: () => undefined });
    } else {
      this.loadTree();
      this.api.categories({ search: this.search(), status: this.statusFilter() as CategoryStatus || undefined, page: this.page(), size: pageSize }).pipe(finalize(() => this.loading.set(false))).subscribe({ next: (result) => { this.categories.set(result.items); this.total.set(result.total); }, error: (failure: unknown) => this.error.set(this.errorMessage(failure)) });
    }
  }
  applyFilters(): void { this.page.set(0); this.loadList(); }
  clearFilters(): void { this.search.set(''); this.statusFilter.set(''); this.categoryFilter.set(''); this.page.set(0); this.loadList(); }
  movePage(delta: number): void { this.page.update((value) => Math.max(0, Math.min(value + delta, Math.ceil(this.total() / this.pageSize()) - 1))); this.loadList(); }
  min(left: number, right: number): number { return Math.min(left, right); }
  loadTree(): void { this.api.categoryTree().subscribe({ next: (nodes) => this.tree.set(nodes), error: () => this.tree.set([]) }); }
  loadUnits(): void { this.api.units().subscribe({ next: (units) => this.units.set(units), error: () => this.units.set([]) }); }
  loadRecord(id: string): void {
    const mode = this.mode();
    this.loading.set(true);
    if (mode.startsWith('product')) {
      this.loadTree(); if (mode === 'product-edit') this.loadUnits();
      const commercialRequest = this.canReadCommercial() ? this.api.productCommercial(id).pipe(catchError(() => of(null))) : of(null);
      forkJoin({ product: this.api.product(id), commercial: commercialRequest }).pipe(finalize(() => this.loading.set(false))).subscribe({
        next: ({ product, commercial }) => {
          this.selectedProduct.set(product); this.commercial.set(commercial);
          if (mode === 'product-edit') this.productForm.patchValue({ ...product, categoryId: product.categoryId ?? '', baseUnitCode: product.baseUnitCode ?? '', description: product.description ?? '', brand: product.brand ?? '', manufacturer: product.manufacturer ?? '', modelNumber: product.modelNumber ?? '', sellingPrice: commercial?.standardSellingPrice ?? '', purchaseCost: commercial?.purchaseReferenceCost ?? '', taxTreatment: commercial?.taxTreatment ?? 'UNCONFIGURED', gstRate: commercial?.gstRate ?? '', hsn: commercial?.hsn ?? '' });
        }, error: (failure: unknown) => this.error.set(this.errorMessage(failure)),
      });
    }
    if (mode.startsWith('category')) this.api.category(id).pipe(finalize(() => this.loading.set(false))).subscribe({ next: (category) => { this.selectedCategory.set(category); if (mode === 'category-edit') this.categoryForm.patchValue({ code: category.code, name: category.name, description: category.description ?? '', parentId: category.parentId ?? '' }); }, error: (failure: unknown) => this.error.set(this.errorMessage(failure)) });
  }
  submitProduct(): void {
    if (this.mode() === 'product-new' && !this.isAdmin()) return;
    if (this.productForm.invalid || this.saving()) { this.productForm.markAllAsTouched(); return; }
    if (!this.validateCommercialChanges()) return;
    this.saving.set(true); this.error.set(''); const value = this.productForm.getRawValue(); const id = this.selectedProduct()?.id; const creating = !id;
    const request = !this.isAdmin() && this.selectedProduct() ? of(this.selectedProduct()!) : id ? this.api.updateProduct(id, { name: value.name, categoryId: value.categoryId || null, baseUnitCode: value.baseUnitCode || null, description: value.description, brand: value.brand, manufacturer: value.manufacturer, modelNumber: value.modelNumber, expectedVersion: this.selectedProduct()!.version }) : this.api.createProduct({ sku: value.sku.trim() || undefined, name: value.name, categoryId: value.categoryId || null, baseUnitCode: value.baseUnitCode || null, description: value.description, brand: value.brand, manufacturer: value.manufacturer, modelNumber: value.modelNumber });
    request.pipe(concatMap((product) => { this.selectedProduct.set(product); return this.saveCommercialChanges(product).pipe(map(() => product)); }), finalize(() => this.saving.set(false))).subscribe({ next: (product) => { this.productForm.markAsPristine(); this.toast.show(creating ? 'Product created.' : 'Product updated.'); void this.router.navigate(['/products', product.id]); }, error: (failure: unknown) => this.error.set(this.errorMessage(failure)) });
  }

  private validateCommercialChanges(): boolean {
    const value = this.productForm.getRawValue(); const current = this.commercial();
    const sellingChanged = this.canManageSellingPrice() && this.decimalKey(value.sellingPrice) !== this.decimalKey(current?.standardSellingPrice ?? '');
    const costChanged = this.canManagePurchaseCost() && this.decimalKey(value.purchaseCost) !== this.decimalKey(current?.purchaseReferenceCost ?? '');
    const taxChanged = this.isSuperAdmin() && (value.taxTreatment !== (current?.taxTreatment ?? 'UNCONFIGURED') || this.decimalKey(value.gstRate) !== this.decimalKey(current?.gstRate ?? '') || value.hsn.trim() !== (current?.hsn ?? ''));
    if (sellingChanged && value.sellingPriceReason.trim().length === 0) { this.productForm.controls.sellingPriceReason.markAsTouched(); this.error.set('A reason is required when changing the selling price.'); return false; }
    if (sellingChanged && (!value.sellingPrice || Number(value.sellingPrice) <= 0)) { this.productForm.controls.sellingPrice.markAsTouched(); this.error.set('Standard selling price must be greater than zero.'); return false; }
    if (costChanged && !value.purchaseCostReason.trim()) { this.productForm.controls.purchaseCostReason.markAsTouched(); this.error.set('A reason is required when changing purchase reference cost.'); return false; }
    if (taxChanged && !value.taxReason.trim()) { this.productForm.controls.taxReason.markAsTouched(); this.error.set('A reason is required when changing tax configuration.'); return false; }
    if (taxChanged && value.taxTreatment === 'TAXABLE' && (!value.gstRate || Number(value.gstRate) <= 0)) { this.productForm.controls.gstRate.markAsTouched(); this.error.set('Taxable products require a positive GST rate.'); return false; }
    if (taxChanged && ['NIL_RATED', 'EXEMPT'].includes(value.taxTreatment) && Number(value.gstRate) !== 0) { this.productForm.controls.gstRate.markAsTouched(); this.error.set('Nil-rated and exempt products require a zero GST rate.'); return false; }
    if (taxChanged && value.taxTreatment === 'UNCONFIGURED' && (value.gstRate || value.hsn)) { this.error.set('Unconfigured tax cannot include a rate or HSN code.'); return false; }
    return true;
  }

  private saveCommercialChanges(product: Product): Observable<ProductCommercial | null> {
    const value = this.productForm.getRawValue(); const current = this.commercial(); let version = product.version;
    let chain: Observable<ProductCommercial | null> = of(current);
    const apply = (request: () => Observable<ProductCommercial>): void => { chain = chain.pipe(concatMap(() => request().pipe(tap((config) => { version = config.version; this.commercial.set(config); this.selectedProduct.update((selected) => selected?.id === product.id ? { ...selected, version } : selected); })))); };
    if (this.canManagePurchaseCost() && this.decimalKey(value.purchaseCost) !== this.decimalKey(current?.purchaseReferenceCost ?? '')) apply(() => this.api.setPurchaseCost(product.id, { value: value.purchaseCost || null, expectedVersion: version, reason: value.purchaseCostReason.trim() }));
    if (this.canManageSellingPrice() && this.decimalKey(value.sellingPrice) !== this.decimalKey(current?.standardSellingPrice ?? '')) apply(() => this.api.setSellingPrice(product.id, { value: value.sellingPrice, expectedVersion: version, reason: value.sellingPriceReason.trim() }));
    const taxChanged = this.isSuperAdmin() && (value.taxTreatment !== (current?.taxTreatment ?? 'UNCONFIGURED') || this.decimalKey(value.gstRate) !== this.decimalKey(current?.gstRate ?? '') || value.hsn.trim() !== (current?.hsn ?? ''));
    if (taxChanged) apply(() => this.api.setTaxConfiguration(product.id, { treatment: value.taxTreatment, rate: value.gstRate || null, hsn: value.hsn.trim() || null, expectedVersion: version, reason: value.taxReason.trim() }));
    return chain;
  }
  private decimalKey(value: string | null): string { return String(value ?? '').trim().replace(/(\.\d*?)0+$/, '$1').replace(/\.$/, ''); }
  submitCategory(): void {
    if (this.categoryForm.invalid || this.saving()) { this.categoryForm.markAllAsTouched(); return; }
    this.saving.set(true); this.error.set(''); const value = this.categoryForm.getRawValue(); const id = this.selectedCategory()?.id;
    const request = id ? this.api.updateCategory(id, { name: value.name, description: value.description, expectedVersion: this.selectedCategory()!.version }) : this.api.createCategory({ ...value, parentId: value.parentId || null });
    request.pipe(finalize(() => this.saving.set(false))).subscribe({ next: () => { this.categoryForm.markAsPristine(); this.toast.show(id ? 'Category updated.' : 'Category created.'); void this.router.navigate(['/categories']); }, error: (failure: unknown) => this.error.set(this.errorMessage(failure)) });
  }
  beginReparent(category: Category): void { if (!this.isAdmin() || category.status === 'ARCHIVED') return; this.error.set(''); this.reparentTarget.set(category); this.reparentForm.reset({ parentId: category.parentId ?? '', reason: '' }); }
  cancelReparent(): void { if (!this.saving()) this.reparentTarget.set(null); }
  submitReparent(): void {
    const category = this.reparentTarget();
    if (!this.isAdmin() || !category || category.status === 'ARCHIVED' || this.reparentForm.invalid || this.saving()) { this.reparentForm.markAllAsTouched(); return; }
    const value = this.reparentForm.getRawValue();
    if ((value.parentId || null) === category.parentId) { this.reparentTarget.set(null); return; }
    this.saving.set(true); this.error.set('');
    this.api.reparentCategory(category.id, { parentId: value.parentId || null, reason: value.reason.trim(), expectedVersion: category.version })
      .pipe(finalize(() => this.saving.set(false)))
      .subscribe({ next: () => { this.reparentTarget.set(null); this.toast.show('Category parent updated.'); this.loadTree(); this.loadList(); }, error: (failure: unknown) => this.error.set(this.errorMessage(failure)) });
  }
  currentParentName(category: Category): string { return category.parentId ? this.categoryName(category.parentId) : 'Root category'; }
  private descendantIds(id: string, nodes: CategoryNode[]): string[] {
    const find = (items: CategoryNode[]): CategoryNode | undefined => {
      for (const node of items) { if (node.id === id) return node; const child = find(node.children ?? []); if (child) return child; }
      return undefined;
    };
    const target = find(nodes);
    const collect = (node: CategoryNode): string[] => (node.children ?? []).flatMap((child) => [child.id, ...collect(child)]);
    return target ? collect(target) : [];
  }
  beginLifecycle(record: Product | Category): void { this.lifecycleTarget.set(record); this.lifecycleChoice.set(this.lifecycleAction(record)); this.lifecycleReason.setValue(''); }
  lifecycleChoices(record: Product | Category): string[] { if (!('sku' in record)) return [this.lifecycleAction(record)]; if (record.status === 'ACTIVE') return ['deactivation', 'archive']; if (record.status === 'INACTIVE') return ['activation', 'archive']; if (record.status === 'ARCHIVED') return ['restoration']; return ['activation']; }
  actionLabel(action: string): string { return ({ activation: 'Activate', deactivation: 'Deactivate', reactivation: 'Reactivate', archive: 'Archive', restoration: 'Restore' } as Record<string,string>)[action] ?? action; }
  isProduct(record: Product | Category): record is Product { return 'sku' in record; }
  requiresLifecycleReason(record: Product | Category): boolean { return !this.isProduct(record) || this.lifecycleChoice() !== 'activation'; }
  canLifecycle(record: Product | null): boolean { return this.isAdmin() && !!record; }
  canDeactivate(): boolean | Promise<boolean> { if (this.saving()) return false; const changed = this.productForm.dirty || this.categoryForm.dirty; return !changed || typeof window === 'undefined' || this.dialogs.discard('Discard unsaved changes?'); }
  @HostListener('document:keydown.escape') closeLifecycleDialog(): void { if (this.reparentTarget()) this.cancelReparent(); else if (this.lifecycleTarget()) this.lifecycleTarget.set(null); else if (this.mode().startsWith('category-')) void this.router.navigate(['/categories']); }
  lifecycleAction(record: Product | Category): string { if ('sku' in record) return ({ DRAFT: 'activation', ACTIVE: 'deactivation', INACTIVE: 'activation', ARCHIVED: 'restoration' } as const)[record.status]; return ({ ACTIVE: 'deactivation', INACTIVE: 'reactivation', ARCHIVED: 'restoration' } as const)[record.status]; }
  confirmLifecycle(): void {
    const record = this.lifecycleTarget(); const reason = this.lifecycleReason.value.trim(); if (!record || (this.requiresLifecycleReason(record) && !reason) || this.saving()) return;
    this.saving.set(true); const action = this.lifecycleChoice();
    const complete = (updated: Product | Category): void => { this.lifecycleTarget.set(null); this.toast.show('Status updated successfully.'); if ('sku' in updated) this.selectedProduct.set(updated); else this.loadList(); };
    if ('sku' in record) this.api.transitionProduct(record.id, action as 'activation'|'deactivation'|'archive'|'restoration', record.version, action === 'activation' ? undefined : reason).pipe(finalize(() => this.saving.set(false))).subscribe({ next: complete, error: (failure: unknown) => this.error.set(this.errorMessage(failure)) });
    else this.api.transitionCategory(record.id, action as 'deactivation'|'reactivation'|'archive'|'restoration', record.version, reason).pipe(finalize(() => this.saving.set(false))).subscribe({ next: complete, error: (failure: unknown) => this.error.set(this.errorMessage(failure)) });
  }
  readonly statusLabel = humanizeStatus;
  categoryName(id: string | null): string { return this.categories().find((category) => category.id === id)?.name ?? this.flattenCategories(this.tree()).find((category) => category.id === id)?.name ?? 'Uncategorized'; }
  isCategoryAvailable(id: string | null): boolean { return !!id && this.categoryOptions().some((category) => category.id === id); }
  canMutate(record: Product | Category | null): boolean { return !!record && record.status !== 'ARCHIVED' && (this.isAdmin() || ('sku' in record && this.canEditProductCommercial())); }
  private isMobile(): boolean { return typeof window !== 'undefined' && window.innerWidth <= 600; }
  private flattenCategories(nodes: CategoryNode[], depth = 0): Array<CategoryNode & { depth: number }> { return nodes.flatMap((node) => [{ ...node, depth }, ...this.flattenCategories(node.children ?? [], depth + 1)]); }
  private errorMessage(failure: unknown): string { const e = failure as {status?: number; error?: {detail?: string; message?: string}}; if (e?.status === 403) return 'You do not have permission to perform this action.'; if (e?.status === 404) return 'This record could not be found.'; if (e?.status === 409) return e.error?.detail ?? e.error?.message ?? 'This record changed or a business rule prevents the action. Reload and try again.'; return e?.error?.detail ?? e?.error?.message ?? 'The request could not be completed. Check the connection and try again.'; }
}
