import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { Subject, throwError } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { ToastService } from '../../core/ui/toast.service';
import { CatalogueApiService } from './catalogue-api.service';
import { CataloguePageComponent } from './catalogue-page.component';

const emptyPage = { items: [], page: 0, size: 25, total: 0 };
const apiMock = {
  products: vi.fn(() => of(emptyPage)), categories: vi.fn(() => of(emptyPage)), categoryTree: vi.fn(() => of([])),
  createProduct: vi.fn(() => of({ id: 'p-1' })), transitionProduct: vi.fn(() => of({ id: 'p-1', status: 'INACTIVE', version: 2 })),
  reparentCategory: vi.fn(() => of({ id: 'cat-1', parentId: 'parent-1', version: 2 })),
};

describe('CataloguePageComponent', () => {
  const configure = async (roles: Array<{ role: string; warehouseId: string | null }>) => {
    apiMock.products.mockClear(); apiMock.categories.mockClear(); apiMock.categoryTree.mockClear(); apiMock.createProduct.mockClear(); apiMock.transitionProduct.mockClear();
    apiMock.reparentCategory.mockClear(); apiMock.reparentCategory.mockReturnValue(of({ id: 'cat-1', parentId: 'parent-1', version: 2 }));
    await TestBed.configureTestingModule({
      imports: [CataloguePageComponent],
      providers: [provideRouter([]), { provide: CatalogueApiService, useValue: apiMock }, { provide: AuthService, useValue: { currentEmployee: () => ({ roles }) } }, { provide: ToastService, useValue: { show: vi.fn() } }],
    }).compileComponents();
    const fixture = TestBed.createComponent(CataloguePageComponent);
    fixture.detectChanges();
    return fixture;
  };

  it('hides catalog write actions from employees without a global Super Admin role', async () => {
    const fixture = await configure([{ role: 'INVENTORY_MANAGER', warehouseId: 'warehouse-1' }]);
    expect(fixture.nativeElement.textContent).not.toContain('Add product');
    expect(fixture.componentInstance.isAdmin()).toBe(false);
  });

  it('renders the product catalog subtitle as text instead of a template expression', async () => {
    const fixture = await configure([{ role: 'SUPER_ADMIN', warehouseId: null }]);

    expect(fixture.nativeElement.querySelector('.subheading')?.textContent.trim()).toBe("Manage your organization's product catalog.");
    expect(fixture.nativeElement.textContent).not.toContain('{{');
  });

  it('recognizes a global Inventory Manager grant as catalog write permission', async () => {
    const fixture = await configure([{ role: 'INVENTORY_MANAGER', warehouseId: null }]);
    expect(fixture.componentInstance.isAdmin()).toBe(true);
  });

  it('exposes only the commercial fields granted by a global role', async () => {
    const sales = await configure([{ role: 'SALES_MANAGER', warehouseId: null }]);
    expect(sales.componentInstance.canManageSellingPrice()).toBe(true);
    expect(sales.componentInstance.canManagePurchaseCost()).toBe(false);
  });

  it('does not infer commercial authority from a warehouse assignment', async () => {
    const scopedSales = await configure([{ role: 'SALES_MANAGER', warehouseId: 'warehouse-1' }]);
    expect(scopedSales.componentInstance.canManageSellingPrice()).toBe(false);
  });

  it('does not submit invalid product forms', async () => {
    const fixture = await configure([{ role: 'SUPER_ADMIN', warehouseId: null }]);
    fixture.componentInstance.mode.set('product-new');
    fixture.componentInstance.submitProduct();
    expect(apiMock.createProduct).not.toHaveBeenCalled();
  });

  it('requires a reason for product deactivation before calling the lifecycle API', async () => {
    const fixture = await configure([{ role: 'SUPER_ADMIN', warehouseId: null }]);
    const product = { id: 'p-1', sku: 'SKU-1', name: 'Tea', status: 'ACTIVE', version: 1 } as never;
    fixture.componentInstance.beginLifecycle(product);
    fixture.componentInstance.confirmLifecycle();
    expect(apiMock.transitionProduct).not.toHaveBeenCalled();
    fixture.componentInstance.lifecycleReason.setValue('Discontinued');
    fixture.componentInstance.confirmLifecycle();
    expect(apiMock.transitionProduct).toHaveBeenCalledWith('p-1', 'deactivation', 1, 'Discontinued');
  });

  it('requires an authorized global catalogue manager to open or submit reparenting', async () => {
    const fixture = await configure([{ role: 'INVENTORY_MANAGER', warehouseId: 'warehouse-1' }]);
    const category = { id: 'cat-1', code: 'A', name: 'A', parentId: null, status: 'ACTIVE', version: 1 } as never;
    fixture.componentInstance.beginReparent(category);
    fixture.componentInstance.reparentTarget.set(category);
    fixture.componentInstance.reparentForm.setValue({ parentId: 'parent-1', reason: 'Move it' });
    fixture.componentInstance.submitReparent();
    expect(apiMock.reparentCategory).not.toHaveBeenCalled();
  });

  it('requires a reason and sends parent, expected version, and trimmed reason', async () => {
    const fixture = await configure([{ role: 'SUPER_ADMIN', warehouseId: null }]);
    const category = { id: 'cat-1', code: 'A', name: 'A', parentId: null, status: 'ACTIVE', version: 7 } as never;
    fixture.componentInstance.beginReparent(category);
    fixture.componentInstance.reparentForm.controls.parentId.setValue('parent-1');
    fixture.componentInstance.submitReparent();
    expect(apiMock.reparentCategory).not.toHaveBeenCalled();
    fixture.componentInstance.reparentForm.controls.reason.setValue('  Organize catalog  ');
    fixture.componentInstance.submitReparent();
    expect(apiMock.reparentCategory).toHaveBeenCalledWith('cat-1', { parentId: 'parent-1', expectedVersion: 7, reason: 'Organize catalog' });
    expect(apiMock.categoryTree).toHaveBeenCalled();
  });

  it('excludes the category and its descendants from eligible parent choices', async () => {
    const fixture = await configure([{ role: 'SUPER_ADMIN', warehouseId: null }]);
    const category = { id: 'cat-1', code: 'A', name: 'A', parentId: null, status: 'ACTIVE', version: 1 } as never;
    fixture.componentInstance.tree.set([
      { id: 'cat-1', status: 'ACTIVE', children: [{ id: 'child-1', status: 'ACTIVE', children: [] }] },
      { id: 'other-1', status: 'ACTIVE', children: [] },
    ] as never);
    fixture.componentInstance.beginReparent(category);
    expect(fixture.componentInstance.reparentOptions().map((item) => item.id)).toEqual(['other-1']);
  });

  it('keeps the dialog open and shows backend concurrency or hierarchy conflicts', async () => {
    const fixture = await configure([{ role: 'SUPER_ADMIN', warehouseId: null }]);
    apiMock.reparentCategory.mockReturnValue(throwError(() => ({ status: 409, error: { detail: 'Category version is stale.' } })) as never);
    const category = { id: 'cat-1', code: 'A', name: 'A', parentId: null, status: 'ACTIVE', version: 1 } as never;
    fixture.componentInstance.beginReparent(category);
    fixture.componentInstance.reparentForm.setValue({ parentId: 'parent-1', reason: 'Move' });
    fixture.componentInstance.submitReparent();
    expect(fixture.componentInstance.reparentTarget()).toEqual(category);
    expect(fixture.componentInstance.error()).toBe('Category version is stale.');
  });

  it('shows server hierarchy validation errors without closing the dialog', async () => {
    const fixture = await configure([{ role: 'SUPER_ADMIN', warehouseId: null }]);
    apiMock.reparentCategory.mockReturnValue(throwError(() => ({ status: 409, error: { detail: 'Category hierarchy cannot exceed three levels.' } })) as never);
    const category = { id: 'cat-1', code: 'A', name: 'A', parentId: null, status: 'ACTIVE', version: 1 } as never;
    fixture.componentInstance.beginReparent(category);
    fixture.componentInstance.reparentForm.setValue({ parentId: 'parent-1', reason: 'Move' });
    fixture.componentInstance.submitReparent();
    expect(fixture.componentInstance.error()).toBe('Category hierarchy cannot exceed three levels.');
    expect(fixture.componentInstance.reparentTarget()).toEqual(category);
  });

  it('prevents duplicate reparent requests while the first request is pending', async () => {
    const fixture = await configure([{ role: 'SUPER_ADMIN', warehouseId: null }]);
    const pending = new Subject<never>();
    apiMock.reparentCategory.mockReturnValue(pending as never);
    const category = { id: 'cat-1', code: 'A', name: 'A', parentId: null, status: 'ACTIVE', version: 1 } as never;
    fixture.componentInstance.beginReparent(category);
    fixture.componentInstance.reparentForm.setValue({ parentId: 'parent-1', reason: 'Move' });
    fixture.componentInstance.submitReparent();
    fixture.componentInstance.submitReparent();
    expect(apiMock.reparentCategory).toHaveBeenCalledTimes(1);
    pending.error({ status: 409, error: { detail: 'Conflict' } });
  });
});
