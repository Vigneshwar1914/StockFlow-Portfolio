import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, Subject, throwError } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { DashboardApiService } from './dashboard-api.service';
import { WarehouseApiService } from '../warehouses/warehouse-api.service';
import { DashboardSummary } from './dashboard.models';
import { dashboardWarehouseScope } from './dashboard.models';
import { DashboardPageComponent } from './dashboard-page.component';

const emptyDashboard: DashboardSummary = {
  activeProducts: 0, inventoryValuation: 0, lowStockProducts: 0, outOfStockProducts: 0,
  pendingPurchaseOrders: 0, pendingSalesOrders: 0, pendingApprovals: 0, pendingTransfers: 0,
  monthlyPurchases: Array.from({ length: 6 }, (_, index) => ({ month: `2026-${String(index + 1).padStart(2, '0')}`, total: 0 })),
  monthlySales: Array.from({ length: 6 }, (_, index) => ({ month: `2026-${String(index + 1).padStart(2, '0')}`, total: 0 })),
  warehouseValuations: [], recentActivity: [],
};
const superAdmin = { currentEmployee: () => ({ roles: [{ role: 'SUPER_ADMIN', warehouseId: null }] }) };

describe('dashboardWarehouseScope', () => {
  it('uses organization scope only for global Super Admin', () => {
    expect(dashboardWarehouseScope({ roles: [{ role: 'SUPER_ADMIN', warehouseId: null }] } as never)).toEqual({ kind: 'organization' });
  });

  it('returns only authorized warehouse scopes for other roles', () => {
    expect(dashboardWarehouseScope({ roles: [
      { role: 'INVENTORY_MANAGER', warehouseId: null },
      { role: 'INVENTORY_MANAGER', warehouseId: 'w-1' },
      { role: 'AUDITOR', warehouseId: 'w-2' },
      { role: 'AUDITOR', warehouseId: 'w-1' },
    ] } as never)).toEqual({ kind: 'warehouses', warehouseIds: ['w-1', 'w-2'] });
  });

  it('returns no access when the user has no warehouse authorization', () => {
    expect(dashboardWarehouseScope({ roles: [{ role: 'SALES_MANAGER', warehouseId: null }] } as never)).toEqual({ kind: 'none' });
    expect(dashboardWarehouseScope(null)).toEqual({ kind: 'none' });
  });
});

describe('DashboardPageComponent empty financial activity', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [{ provide: WarehouseApiService, useValue: { listAll: () => of([
          {id:'w-1', name:'Hyderabad', warehouseCode:'HYD'},
          {id:'w-2', name:'Bengaluru', warehouseCode:'BLR'},
          {id:'w-9', name:'Central', warehouseCode:'CTR'},
        ]) } }] });
  });

  it('initializes monthly activity after an asynchronous response inserts the chart canvas', async () => {
    const dashboardResponse = new Subject<DashboardSummary>();
    await TestBed.configureTestingModule({
      imports: [DashboardPageComponent],
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: superAdmin },
        { provide: DashboardApiService, useValue: { dashboard: () => dashboardResponse, alerts: () => of({ content: [], page: 0, size: 6, totalElements: 0, totalPages: 0 }) } },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(DashboardPageComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const canvasAvailableAtRender: boolean[] = [];
    vi.spyOn(component as any, 'renderChart').mockImplementation(() => {
      canvasAvailableAtRender.push(Reflect.get(component, 'chartCanvas') !== undefined);
    });

    dashboardResponse.next({ ...emptyDashboard, inventoryValuation: '250330.000000', monthlySales: [{ month: '2026-12', total: '1200.00' }] });
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.currency-value').textContent).toBe('INR 2,50,330');
    expect(canvasAvailableAtRender).toContain(true);
    expect(fixture.nativeElement.querySelector('.chart-area canvas')).not.toBeNull();
    fixture.destroy();
  });

  it('renders zero KPIs and an empty state instead of a zero-only chart', async () => {
    await TestBed.configureTestingModule({
      imports: [DashboardPageComponent],
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: superAdmin },
        { provide: DashboardApiService, useValue: { dashboard: () => of(emptyDashboard), alerts: () => of({ content: [], page: 0, size: 6, totalElements: 0, totalPages: 0 }) } },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(DashboardPageComponent);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.currency-value').textContent).toBe('INR 0');
    expect(fixture.nativeElement.querySelector('.currency-value .currency-code').textContent.trim()).toBe('INR');
    expect(fixture.componentInstance.hasFinancialActivity).toBe(false);
    expect(Reflect.get(fixture.componentInstance, 'hasFinancialAccess')).toBe(true);
    expect(fixture.nativeElement.textContent).toContain('No purchase or sales activity yet.');
    expect(fixture.nativeElement.querySelector('canvas')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('No stock activity yet');
    expect(fixture.nativeElement.textContent).toContain('Nothing needs attention');
    expect(fixture.nativeElement.textContent).toContain('No warehouse valuation is available.');
  });

  it('shows alert failures separately from a genuinely empty alert list', async () => {
    await TestBed.configureTestingModule({
      imports: [DashboardPageComponent],
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: superAdmin },
        { provide: DashboardApiService, useValue: { dashboard: () => of(emptyDashboard), alerts: () => throwError(() => new Error('synthetic alerts failure')) } },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(DashboardPageComponent);
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain("Alerts couldn't load.");
    expect(fixture.nativeElement.textContent).not.toContain('Nothing needs attention');
  });

  it('expands monthly activity and omits warehouse values when the role has no valuation access', async () => {
    const restrictedDashboard = { ...emptyDashboard, inventoryValuation: null };
    await TestBed.configureTestingModule({
      imports: [DashboardPageComponent],
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: superAdmin },
        { provide: DashboardApiService, useValue: { dashboard: () => of(restrictedDashboard), alerts: () => of({ content: [], page: 0, size: 6, totalElements: 0, totalPages: 0 }) } },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(DashboardPageComponent);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.analytics-grid')?.classList.contains('single-panel')).toBe(true);
    expect(fixture.nativeElement.querySelector('.warehouse-card')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('No purchase or sales activity yet.');
  });

  it('requires a selection for an inventory manager with two warehouses', async () => {
    const dashboard = vi.fn(() => of(emptyDashboard));
    const alerts = vi.fn(() => of({ content: [], page: 0, size: 6, totalElements: 0, totalPages: 0 }));
    await TestBed.configureTestingModule({
      imports: [DashboardPageComponent],
      providers: [provideRouter([]),
        { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [
          { role: 'INVENTORY_MANAGER', warehouseId: 'w-1' },
          { role: 'INVENTORY_MANAGER', warehouseId: 'w-2' },
        ] }) } },
        { provide: DashboardApiService, useValue: { dashboard, alerts } }],
    }).compileComponents();
    const fixture = TestBed.createComponent(DashboardPageComponent);
    fixture.detectChanges();
    expect(dashboard).not.toHaveBeenCalled();
    expect(fixture.nativeElement.textContent).toContain('Choose a warehouse');
    const options = fixture.nativeElement.querySelector('select').textContent;
    expect(options).toContain('Hyderabad (HYD)');
    expect(options).toContain('Bengaluru (BLR)');
    expect(options).not.toMatch(/Central|w-1|w-2/);
    fixture.componentInstance.selectWarehouse('w-2');
    expect(dashboard).toHaveBeenCalledWith('w-2');
    expect(alerts).toHaveBeenCalledWith(0, 6, 'w-2');
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Enabled at this warehouse');
    for (const width of [375, 1280]) {
      fixture.nativeElement.style.width = width + 'px';
      const descriptions = fixture.nativeElement.querySelectorAll('.metric-card small');
      expect(descriptions.length).toBeGreaterThanOrEqual(4);
      for (const element of descriptions) {
        const style = getComputedStyle(element);
        expect(style.whiteSpace).not.toBe('nowrap');
        expect(style.textOverflow).not.toBe('ellipsis');
      }
    }
    expect(fixture.nativeElement.textContent).toContain('Positive sellable stock at or below threshold');
    fixture.componentInstance.selectWarehouse('unauthorized');
    expect(dashboard).toHaveBeenCalledTimes(1);
  });

  it('keeps the selected warehouse and its summary together after a late response', () => {
    const first = new Subject<DashboardSummary>();
    const listAll = vi.fn().mockReturnValueOnce(throwError(() => new Error('Offline')))
      .mockReturnValue(of([{id:'a', name:'North', warehouseCode:'N'}, {id:'b', name:'South', warehouseCode:'S'}]));
    TestBed.configureTestingModule({ providers: [provideRouter([]),
      { provide: AuthService, useValue: { currentEmployee: () => ({
        roles: ['a','b'].map(warehouseId => ({role: 'INVENTORY_MANAGER', warehouseId})),
      }) } },
      { provide: WarehouseApiService, useValue: { listAll } },
      { provide: DashboardApiService, useValue: {
        dashboard: (id: string) => id === 'a' ? first : of({...emptyDashboard, activeProducts: 2}),
        alerts: () => of({ content: [], totalElements: 0 }),
      } },
    ] });
    const fixture = TestBed.createComponent(DashboardPageComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Some warehouse names are unavailable');
    fixture.componentInstance.loadWarehouseLabels();
    fixture.detectChanges();
    const select: HTMLSelectElement = fixture.nativeElement.querySelector('select');
    for (const id of ['a', 'b']) {
      select.value = id;
      select.dispatchEvent(new Event('change'));
      fixture.detectChanges();
    }
    first.next({...emptyDashboard, activeProducts: 1});
    expect(select.selectedOptions[0].textContent).toContain('South (S)');
    expect(fixture.componentInstance.data()?.activeProducts).toBe(2);
  });

  it('shows a no-access state and makes no request when no warehouse is authorized', async () => {
    const dashboard = vi.fn(() => of(emptyDashboard));
    await TestBed.configureTestingModule({
      imports: [DashboardPageComponent],
      providers: [provideRouter([]),
        { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [{ role: 'SALES_MANAGER', warehouseId: null }] }) } },
        { provide: DashboardApiService, useValue: { dashboard, alerts: vi.fn() } }],
    }).compileComponents();
    const fixture = TestBed.createComponent(DashboardPageComponent);
    fixture.detectChanges();
    expect(dashboard).not.toHaveBeenCalled();
    expect(fixture.nativeElement.textContent).toContain('No warehouse access is available');
  });

  it('loads a sole authorized warehouse automatically and keeps Super Admin organization scope unfiltered', async () => {
    const dashboard = vi.fn(() => of(emptyDashboard));
    const alerts = vi.fn(() => of({ content: [], page: 0, size: 6, totalElements: 0, totalPages: 0 }));
    await TestBed.configureTestingModule({
      imports: [DashboardPageComponent], providers: [provideRouter([]),
        { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [{ role: 'WAREHOUSE_STAFF', warehouseId: 'w-9' }] }) } },
        { provide: DashboardApiService, useValue: { dashboard, alerts } }],
    }).compileComponents();
    const fixture = TestBed.createComponent(DashboardPageComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Central (CTR)');
    expect(dashboard).toHaveBeenCalledWith('w-9');
    expect(alerts).toHaveBeenCalledWith(0, 6, 'w-9');
  });
});
