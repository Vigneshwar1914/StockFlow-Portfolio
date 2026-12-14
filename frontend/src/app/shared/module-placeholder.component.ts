import { Component, inject } from '@angular/core';
import { ActivatedRoute } from '@angular/router';

const TITLES: Record<string, string> = {
  products: 'Products', categories: 'Categories', suppliers: 'Suppliers', warehouses: 'Warehouses', inventory: 'Inventory',
  'purchase-orders': 'Purchase orders', 'goods-receipts': 'Goods receipts', customers: 'Customers', 'sales-orders': 'Sales orders',
  'warehouse-transfers': 'Stock transfers', 'stock-adjustments': 'Stock adjustments', reports: 'Reports', employees: 'Employees', audit: 'Audit history', settings: 'Settings',
};

@Component({
  selector: 'app-module-placeholder',
  template: `<section class="placeholder"><p class="eyebrow">STOCKFLOW MODULE</p><h1>{{ title }}</h1><p>This module is planned for a later frontend batch. No actions or sample records are shown here.</p><span class="material-symbols-outlined" aria-hidden="true">construction</span></section>`,
  styles: [`:host{display:block}.placeholder{position:relative;min-height:260px;padding:28px;border:1px solid var(--sf-hairline);border-radius:6px;background:var(--sf-paper)}.eyebrow{margin:0 0 7px;color:var(--sf-muted);font:600 10px var(--sf-interface);letter-spacing:.1em}.placeholder h1{margin:0;font:700 26px var(--sf-display);color:var(--sf-ink)}.placeholder p:not(.eyebrow){max-width:500px;color:var(--sf-muted);font:13px/1.6 var(--sf-interface)}.placeholder>.material-symbols-outlined{position:absolute;right:28px;bottom:24px;color:var(--sf-sage);font-size:34px}`],
})
export class ModulePlaceholderComponent {
  private readonly route = inject(ActivatedRoute);
  readonly title = this.route.snapshot.data['title'] ?? TITLES[this.route.snapshot.paramMap.get('module') ?? ''] ?? 'Module';
}
