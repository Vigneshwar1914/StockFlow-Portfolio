import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { provideRouter } from '@angular/router';
import { ActivatedRoute } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';
import { CatalogueApiService } from '../catalogue/catalogue-api.service';
import { CustomerApiService } from '../customers/customer-api.service';
import { WarehouseApiService } from '../warehouses/warehouse-api.service';
import { SalesOrderApiService } from './sales-order-api.service';
import { SalesOrdersPageComponent } from './sales-orders-page.component';

describe('SalesOrdersPageComponent customer access', () => {
  it('renders the remaining quantity for numeric sales API values', () => {
    const line = JSON.parse('{"quantity":4,"dispatchedQuantity":2}');
    expect(SalesOrdersPageComponent.prototype.remaining(line)).toBe('2');
  });

  it('removes insignificant decimal zeros from the remaining dispatch quantity', () => {
    const line = { quantity: '4.000000', dispatchedQuantity: '2.000000' };
    expect(SalesOrdersPageComponent.prototype.remaining(line)).toBe('2');
  });

  it('lets sales managers select an active customer without requesting protected customer data', async () => {
    const customerOptions=vi.fn(()=>of({content:[{id:"c1",customerCode:"CUS-1",legalName:"Corner Store"}],page:0,size:25,totalElements:1}));
    const listCustomers = vi.fn(() => of({ content: [], page: 0, size: 100, totalElements: 0 }));
    await TestBed.configureTestingModule({
      imports: [SalesOrdersPageComponent],
      providers: [
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { paramMap: { get: () => null }, routeConfig: { path: 'sales-orders/new' } } },
        },
        {
          provide: AuthService,
          useValue: {
            currentEmployee: () => ({
              id: 'sales-1',
              roles: [{ role: 'SALES_MANAGER', warehouseId: 'warehouse-1' }],
              globalCapabilities: ['SELLING_PRICE_MANAGE'],
            }),
          },
        },
        { provide: CustomerApiService, useValue: { list: listCustomers } },
        {
          provide: WarehouseApiService,
          useValue: { listAll: () => of([]) },
        },
        {
          provide: CatalogueApiService,
          useValue: {
            products: () => of({ items: [], page: 0, size: 100, total: 0 }),
            units: () => of([]),
          },
        },
        { provide: SalesOrderApiService, useValue: {customerOptions} },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(SalesOrdersPageComponent);
    fixture.detectChanges();

    const component = fixture.componentInstance;
    expect(listCustomers).not.toHaveBeenCalled();
    expect(customerOptions).toHaveBeenCalledWith('',0,25);
    expect(fixture.nativeElement.querySelector('input[formControlName="customerId"]')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('Corner Store');
    component.createForm.controls.customerId.setValue('not-a-uuid');
    expect(component.createForm.controls.customerId.invalid).toBe(true);
    component.createForm.controls.customerId.setValue('b82f037a-6e79-4f83-8d11-a6cc5b378f98');
    expect(component.createForm.controls.customerId.valid).toBe(true);
  });

  it('offers a searchable authorized customer selector with paged results', async () => {
    const customer = {
      id: 'b82f037a-6e79-4f83-8d11-a6cc5b378f98',
      customerCode: 'C-001',
      legalName: 'Northwind Stores',
    };
    const customerList = vi.fn(() => of({ content: [customer], page: 0, size: 25, totalElements: 40 }));
    await TestBed.configureTestingModule({
      imports: [SalesOrdersPageComponent],
      providers: [
        provideRouter([]),
        { provide: ActivatedRoute, useValue: { snapshot: { paramMap: { get: () => null }, routeConfig: { path: 'sales-orders/new' } } } },
        { provide: AuthService, useValue: { currentEmployee: () => ({ roles: [{ role: 'SUPER_ADMIN', warehouseId: null }], globalCapabilities: [] }) } },
        { provide: CustomerApiService, useValue: { list: customerList } },
        { provide: WarehouseApiService, useValue: { listAll: () => of([]) } },
        { provide: CatalogueApiService, useValue: { products: () => of({ items: [], page: 0, size: 100, total: 0 }), units: () => of([]) } },
        { provide: SalesOrderApiService, useValue: {} },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(SalesOrdersPageComponent);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('input[placeholder="Search by customer name or code"]')).not.toBeNull();
    expect(fixture.nativeElement.textContent).toContain('C-001 · Northwind Stores');
    expect(fixture.nativeElement.textContent).toContain('Load more customers');
    vi.useFakeTimers();
    try {
      fixture.componentInstance.searchCustomers('Northwind');
      vi.advanceTimersByTime(250);
      expect(customerList).toHaveBeenLastCalledWith({ search: 'Northwind', status: 'ACTIVE', page: 0, size: 25 });
      expect(fixture.componentInstance.customers()).toEqual([customer]);
    } finally {
      vi.useRealTimers();
    }
  });

  it('uses a single authorized customer page for readable sales-order labels', async () => {
    const customer = {
      id: 'b82f037a-6e79-4f83-8d11-a6cc5b378f98',
      customerCode: 'C-001',
      legalName: 'Northwind Stores',
    };
    const customerList = vi.fn(() => of({ content: [customer], page: 0, size: 100, totalElements: 1 }));
    const order = {
      id: 'sales-1',
      orderNumber: 'SO-000001',
      warehouseCode: 'HYD',
      warehouseName: 'Hyderabad',
      customerId: customer.id,
      warehouseId: 'warehouse-1',
      status: 'DRAFT',
      netTotal: '10.00',
      taxTotal: '1.00',
      orderTotal: '11.00',
      lines: [],
      version: 1,
      createdAt: '2026-12-07T00:00:00Z',
    };
    await TestBed.configureTestingModule({
      imports: [SalesOrdersPageComponent],
      providers: [
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { paramMap: { get: () => null }, routeConfig: { path: 'sales-orders' } } },
        },
        {
          provide: AuthService,
          useValue: {
            currentEmployee: () => ({
              id: 'sales-reader',
              roles: [],
              globalCapabilities: ['SELLING_PRICE_READ', 'CUSTOMER_MANAGE'],
            }),
          },
        },
        { provide: CustomerApiService, useValue: { list: customerList } },
        {
          provide: WarehouseApiService,
          useValue: { listAll: () => of([]) },
        },
        { provide: CatalogueApiService, useValue: {} },
        {
          provide: SalesOrderApiService,
          useValue: { list: () => of({ content: [order], page: 0, size: 20, totalElements: 1 }) },
        },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(SalesOrdersPageComponent);
    fixture.detectChanges();

    expect(customerList).toHaveBeenCalledTimes(1);
    expect(fixture.nativeElement.textContent).toContain('HYD · Hyderabad');
    expect(fixture.nativeElement.textContent).toContain('C-001 · Northwind Stores');
    expect(fixture.componentInstance.customerLabel(customer.id)).toBe('C-001 · Northwind Stores');
  });

  it('shows a consistent restricted customer label without making a customer lookup', async () => {
    const customerList = vi.fn();
    const customerGet = vi.fn();
    const order = {
      id: 'sales-2', orderNumber: 'SO-000002', warehouseCode: 'HYD', warehouseName: 'Hyderabad',
      customerId: 'restricted-customer', warehouseId: 'warehouse-1', status: 'DRAFT',
      netTotal: null, taxTotal: null, orderTotal: null, lines: [], version: 1,
      createdAt: '2026-12-07T00:00:00Z',
    };
    await TestBed.configureTestingModule({
      imports: [SalesOrdersPageComponent],
      providers: [
        provideRouter([]),
        { provide: ActivatedRoute, useValue: { snapshot: { paramMap: { get: () => 'sales-2' }, routeConfig: { path: 'sales-orders/:id' } } } },
        { provide: AuthService, useValue: { currentEmployee: () => ({ id: 'auditor', roles: [{ role: 'AUDITOR', warehouseId: 'warehouse-1' }], globalCapabilities: [] }) } },
        { provide: CustomerApiService, useValue: { list: customerList, get: customerGet } },
        { provide: WarehouseApiService, useValue: { listAll: () => of([]) } },
        { provide: CatalogueApiService, useValue: {} },
        { provide: SalesOrderApiService, useValue: { get: () => of(order) } },
      ],
    }).compileComponents();
    const fixture = TestBed.createComponent(SalesOrdersPageComponent);
    fixture.detectChanges();
    expect(fixture.componentInstance.customerLabel(order.customerId)).toBe('Customer information restricted');
    expect(customerList).not.toHaveBeenCalled();
    expect(customerGet).not.toHaveBeenCalled();
    expect(fixture.nativeElement.textContent).not.toContain('Customer Customer');
  });
});
