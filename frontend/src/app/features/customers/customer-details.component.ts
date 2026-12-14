import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { CommonModule } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { switchMap } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { isGlobalSuperAdmin } from '../../core/auth/auth.models';
import { WarehouseApiService } from '../warehouses/warehouse-api.service';
import { Customer, CustomerApiService } from './customer-api.service';
import { humanizeStatus } from '../../shared/humanize-status';

type Action = 'submit' | 'approve' | 'reject' | 'suspend' | 'reinstate' | 'archive';
@Component({
  selector: 'app-customer-details',
  standalone: true,
  imports: [ContextBackButtonComponent, CommonModule, FormsModule, RouterLink],
  templateUrl: './customer-details.component.html',
  styleUrl: './customer-details.component.scss',
})
export class CustomerDetailsComponent {
  readonly statusLabel = humanizeStatus;
  private readonly api = inject(CustomerApiService);
  private readonly reauth = inject(WarehouseApiService);
  private readonly route = inject(ActivatedRoute);
  private readonly auth = inject(AuthService);
  readonly id = this.route.snapshot.paramMap.get('id') ?? '';
  readonly customer = signal<Customer | null>(null);
  readonly loading = signal(false);
  readonly saving = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly action = signal<Action | null>(null);
  readonly reason = signal('');
  readonly password = signal('');
  readonly canManage = computed(
    () => this.auth.currentEmployee()?.globalCapabilities?.includes('CUSTOMER_MANAGE') ?? false,
  );
  readonly canReview = computed(() => isGlobalSuperAdmin(this.auth.currentEmployee()));
  constructor() {
    this.load();
  }
  load(): void {
    this.loading.set(true);
    this.error.set('');
    this.api.get(this.id).subscribe({
      next: (c) => {
        this.customer.set(c);
        this.loading.set(false);
      },
      error: (e) => {
        this.error.set(e?.error?.detail ?? 'Customer details could not be loaded.');
        this.loading.set(false);
      },
    });
  }
  canEdit(): boolean {
    return ['DRAFT', 'REJECTED', 'ACTIVE'].includes(this.customer()?.status ?? '');
  }
  availableActions(): Action[] {
    const s = this.customer()?.status;
    return s === 'DRAFT'
      ? ['submit', 'archive']
      : s === 'PENDING_APPROVAL' && this.canReview()
        ? ['approve', 'reject']
        : s === 'ACTIVE'
          ? ['suspend']
          : s === 'SUSPENDED'
            ? ['reinstate', 'archive']
            : s === 'REJECTED'
              ? ['archive']
              : [];
  }
  open(action: Action): void {
    this.action.set(action);
    this.reason.set('');
    this.password.set('');
    this.error.set('');
  }
  close(): void {
    this.action.set(null);
    this.reason.set('');
    this.password.set('');
  }
  confirm(): void {
    const c = this.customer();
    const action = this.action();
    if (!c || !action || this.saving()) return;
    if (action !== 'submit' && !this.reason().trim()) return;
    if ((action === 'approve' || action === 'reject') && !this.password()) return;
    this.saving.set(true);
    this.error.set('');
    let request;
    if (action === 'submit') request = this.api.submit(c.id, c.version);
    else if (action === 'approve' || action === 'reject')
      request = this.reauth
        .reauthenticate(this.password())
        .pipe(
          switchMap(() =>
            this.api.decide(
              c.id,
              c.version,
              action === 'approve' ? 'APPROVED' : 'REJECTED',
              this.reason().trim(),
            ),
          ),
        );
    else request = this.api.transition(c.id, action, c.version, this.reason().trim());
    request.subscribe({
      next: (updated) => {
        this.customer.set(updated);
        this.notice.set(
          `Customer ${({ submit: 'submitted', approve: 'approved', reject: 'rejected', suspend: 'suspended', reinstate: 'reinstated', archive: 'archived' } as const)[action]} successfully.`,
        );
        this.saving.set(false);
        this.close();
      },
      error: (e) => {
        this.error.set(e?.error?.detail ?? 'Customer action could not be completed.');
        this.saving.set(false);
        if (e?.status === 0) this.load();
      },
    });
  }
  label(action: Action): string {
    return {
      submit: 'Submit for approval',
      approve: 'Approve customer',
      reject: 'Reject customer',
      suspend: 'Suspend customer',
      reinstate: 'Reinstate customer',
      archive: 'Archive customer',
    }[action];
  }
  needsReason(): boolean {
    return this.action() !== 'submit';
  }
  needsPassword(): boolean {
    return this.action() === 'approve' || this.action() === 'reject';
  }
}
