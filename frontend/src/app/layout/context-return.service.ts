import { Injectable, inject } from '@angular/core';
import { Router } from '@angular/router';

export interface ContextReturnLink { path: string; label: string }

@Injectable({ providedIn: 'root' })
export class ContextReturnService {
  private readonly router = inject(Router);

  get link(): ContextReturnLink | null {
    const parsed = this.router.parseUrl(this.router.url);
    const requestedReturn = parsed.queryParams['returnTo'];
    if (requestedReturn === '/goods-receipts') return { path: '/goods-receipts', label: 'goods receipts' };

    if (parsed.root.children['primary']?.segments.map(segment => segment.path).join('/') === 'supplier-offers') {
      const supplierId = parsed.queryParams['supplierId'];
      return supplierId
        ? { path: `/suppliers/${encodeURIComponent(supplierId)}`, label: 'supplier record' }
        : { path: '/suppliers', label: 'suppliers' };
    }

    const path = parsed.root.children['primary']?.segments.map(segment => segment.path).join('/') ?? '';
    const employeeAccess = path.match(/^employees\/([^/]+)\/access$/);
    if (employeeAccess) return { path: `/employees/${encodeURIComponent(employeeAccess[1])}`, label: 'employee' };

    const [module, child] = path.split('/');
    if (!child) return null;
    const labels: Record<string, string> = {
      'warehouse-transfers': 'stock transfers', 'stock-adjustments': 'stock adjustments',
      inventory: 'inventory', warehouses: 'warehouses', 'purchase-orders': 'purchase orders',
      'goods-receipts': 'goods receipts', customers: 'customers', suppliers: 'suppliers',
      products: 'products', categories: 'categories', employees: 'employees', 'sales-orders': 'sales orders',
    };
    const label = module === 'stock-adjustments' && child === 'opening' ? 'stock adjustments' : labels[module];
    return label ? { path: `/${module}`, label } : null;
  }

  get queryParams(): Record<string, string> {
    const query = { ...this.router.parseUrl(this.router.url).queryParams };
    delete query['returnTo'];
    const path = this.router.parseUrl(this.router.url).root.children['primary']?.segments.map(segment => segment.path).join('/') ?? '';
    return path.startsWith('stock-adjustments/opening/') ? { ...query, tab: 'opening' } : query;
  }
}
