import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { CommonModule } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { CustomerApiService, Customer } from './customer-api.service';
import { AuthService } from '../../core/auth/auth.service';
import { humanizeStatus } from '../../shared/humanize-status';

@Component({
  selector: 'app-customer-list',
  standalone: true,
  imports: [ContextBackButtonComponent, CommonModule, FormsModule, RouterLink],
  templateUrl: './customer-list.component.html',
  styleUrl: './customer-list.component.scss',
})
export class CustomerListComponent {
  readonly statusLabel = humanizeStatus;
  private readonly api = inject(CustomerApiService);
  private readonly auth = inject(AuthService);
  readonly canManage = () =>
    this.auth.currentEmployee()?.globalCapabilities?.includes('CUSTOMER_MANAGE') ?? false;
  readonly rows = signal<Customer[]>([]);
  readonly loading = signal(false);
  readonly error = signal('');
  readonly page = signal(0);
  readonly total = signal(0);
  readonly search = signal('');
  readonly status = signal('');
  readonly size = 25;
  constructor() {
    this.load();
  }
  load(): void {
    this.loading.set(true);
    this.error.set('');
    this.api
      .list({
        search: this.search().trim() || undefined,
        status: this.status() || undefined,
        page: this.page(),
        size: this.size,
      })
      .subscribe({
        next: (r) => {
          this.rows.set(r.content);
          this.total.set(r.totalElements);
          this.loading.set(false);
        },
        error: (e) => {
          this.error.set(e?.error?.detail ?? 'Customers could not be loaded.');
          this.loading.set(false);
        },
      });
  }
  apply(): void {
    this.page.set(0);
    this.load();
  }
  clear(): void {
    this.search.set('');
    this.status.set('');
    this.page.set(0);
    this.load();
  }
  move(delta: number): void {
    const target = this.page() + delta;
    if (this.loading() || target < 0 || target * this.size >= this.total()) return;
    this.page.set(target);
    this.load();
  }
}
