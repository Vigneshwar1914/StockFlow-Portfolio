import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { Component, HostListener, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { catchError, finalize, of } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { EmployeeApiService, EmployeeLifecycle, EmployeeRecord, EmployeeRole } from './employee-api.service';
import { WarehouseApiService } from '../warehouses/warehouse-api.service';
import { focusEmployeeDialog, restoreEmployeeFocus, trapEmployeeDialogTab } from './employee-dialog-focus';

type EmployeeAction = 'resend' | 'deactivate' | 'reactivate' | 'lock' | 'unlock' | 'revoke-sessions';
const ROLES: EmployeeRole[] = ['SUPER_ADMIN', 'INVENTORY_MANAGER', 'PROCUREMENT_MANAGER', 'WAREHOUSE_STAFF', 'SALES_MANAGER', 'AUDITOR'];

@Component({
  selector: 'app-employee-list', imports: [ContextBackButtonComponent, RouterLink], templateUrl: './employee-list.component.html', styleUrl: './employee-list.component.scss',
})
export class EmployeeListComponent {
  private readonly api = inject(EmployeeApiService);
  private readonly warehouseApi = inject(WarehouseApiService);
  private readonly auth = inject(AuthService);
  readonly records = signal<EmployeeRecord[]>([]);
  readonly total = signal(0);
  readonly warehouses = signal<{ id: string; warehouseCode: string; name: string }[]>([]);
  readonly queryDraft = signal('');
  readonly query = signal('');
  readonly role = signal<EmployeeRole | ''>('');
  readonly warehouse = signal('');
  readonly lifecycle = signal<EmployeeLifecycle | 'LOCKED' | ''>('');
  readonly page = signal(0);
  readonly size = 25;
  readonly loading = signal(false);
  readonly mutating = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly actionTarget = signal<EmployeeRecord | null>(null);
  readonly action = signal<EmployeeAction | null>(null);
  readonly filteredRecords = computed(() => this.lifecycle() === 'LOCKED' ? this.records().filter((record) => record.accountLocked) : this.records());
  readonly localLockCount = computed(() => this.records().filter((record) => record.accountLocked).length);
  readonly roleOptions = ROLES;
  readonly currentEmployeeId = computed(() => this.auth.currentEmployee()?.id ?? '');
  private trigger: HTMLElement | null = null;

  constructor() {
    this.load();
    this.warehouseApi.listAll().pipe(catchError(() => of(null))).subscribe((rows) => {
      if (rows) this.warehouses.set(rows.filter((warehouse) => warehouse.lifecycleStatus === 'DRAFT' || warehouse.lifecycleStatus === 'ACTIVE')
        .map(({ id, warehouseCode, name }) => ({ id, warehouseCode, name })));
    });
  }

  load(page = this.page()): void {
    this.loading.set(true); this.error.set('');
    const selectedLifecycle = this.lifecycle();
    const lifecycle = selectedLifecycle === 'LOCKED' ? undefined : selectedLifecycle || undefined;
    this.api.list({ search: this.query() || undefined, role: this.role() || undefined, warehouse: this.warehouse() || undefined, lifecycle, page, size: this.size })
      .pipe(finalize(() => this.loading.set(false)), catchError((error) => { this.error.set(this.messageOf(error)); return of(null); }))
      .subscribe((result) => { if (result) { this.records.set(result.items); this.total.set(result.total); this.page.set(result.page); } });
  }

  applyFilters(): void { this.query.set(this.queryDraft().trim()); this.page.set(0); this.load(0); }
  clearFilters(): void { this.queryDraft.set(''); this.query.set(''); this.role.set(''); this.warehouse.set(''); this.lifecycle.set(''); this.page.set(0); this.load(0); }
  previous(): void { if (this.page() > 0 && !this.loading()) this.load(this.page() - 1); }
  next(): void { if ((this.page() + 1) * this.size < this.total() && !this.loading()) this.load(this.page() + 1); }
  roleLabel(role: EmployeeRole): string { return ({ SUPER_ADMIN: 'Super Admin', INVENTORY_MANAGER: 'Inventory Manager', PROCUREMENT_MANAGER: 'Procurement Manager', WAREHOUSE_STAFF: 'Warehouse Staff', SALES_MANAGER: 'Sales Manager', AUDITOR: 'Auditor' })[role]; }
  adminLabel(employee: EmployeeRecord): string { return employee.lifecycleStatus === 'DEACTIVATED' ? 'Deactivated' : 'Active'; }
  activationLabel(employee: EmployeeRecord): string { return employee.lifecycleStatus === 'PENDING_ACTIVATION' ? 'Pending activation' : employee.lifecycleStatus === 'ACTIVE' ? 'Activated' : 'Not reported while deactivated'; }
  warehouseName(id: string): string { const item = this.warehouses().find((warehouse) => warehouse.id === id); return item ? `${item.warehouseCode} · ${item.name}` : id; }
  openAction(employee: EmployeeRecord, action: EmployeeAction): void { this.trigger = document.activeElement instanceof HTMLElement ? document.activeElement : null; this.actionTarget.set(employee); this.action.set(action); focusEmployeeDialog(); }
  cancelAction(): void { if (!this.mutating()) { this.action.set(null); this.actionTarget.set(null); restoreEmployeeFocus(this.trigger); this.trigger = null; } }
  confirmAction(): void {
    const target = this.actionTarget(); const action = this.action();
    if (!target || !action || this.mutating()) return;
    this.mutating.set(true); this.error.set(''); this.notice.set('');
    const request = action === 'resend' ? this.api.resendActivation(target.id)
      : action === 'deactivate' ? this.api.deactivate(target.id)
        : action === 'reactivate' ? this.api.reactivate(target.id)
          : action === 'lock' ? this.api.setLocked(target.id, true)
            : action === 'unlock' ? this.api.setLocked(target.id, false)
              : this.api.revokeSessions(target.id);
    let failed = false;
    request.pipe(finalize(() => this.mutating.set(false)), catchError((error) => { failed = true; const message=this.messageOf(error);this.load();this.error.set(message);return of(void 0); }))
      .subscribe((result) => {
        if (failed) return;
        this.notice.set(action === 'resend' ? 'Activation request accepted. Email delivery is not confirmed.' : 'The account action completed.');
        this.action.set(null); this.actionTarget.set(null); restoreEmployeeFocus(this.trigger); this.trigger = null; this.load();
      });
  }
  @HostListener('document:keydown', ['$event']) handleDialogKey(event: KeyboardEvent): void { if (this.actionTarget()) trapEmployeeDialogTab(event); }
  @HostListener('document:keydown.escape') escape(): void { if (this.actionTarget()) this.cancelAction(); }
  canMutate(employee: EmployeeRecord): boolean { return employee.id !== this.currentEmployeeId(); }
  rangeStart(): number { return this.total() ? this.page() * this.size + 1 : 0; }
  rangeEnd(): number { return Math.min((this.page() + 1) * this.size, this.total()); }
  actionTitle(): string {
    const labels: Record<EmployeeAction, string> = { resend: 'Resend activation invitation', deactivate: 'Deactivate account', reactivate: 'Reactivate account', lock: 'Lock account', unlock: 'Unlock account', 'revoke-sessions': 'Revoke all sessions' };
    const action = this.action(); return action ? labels[action] : '';
  }
  actionDescription(): string {
    const descriptions: Record<EmployeeAction, string> = {
      resend: 'An activation request will be issued for this pending employee. Acceptance confirms the request, not email delivery.',
      deactivate: 'This prevents sign-in, revokes the employee’s sessions and assignments, and preserves the employee record and history.',
      reactivate: 'This restores administrative eligibility only. It does not clear a lockout or restore roles, warehouses, sessions, or pending activation.',
      lock: 'This locks the account and revokes its existing sessions. Role and warehouse assignments remain unchanged.',
      unlock: 'This clears the security lockout only. Administrative status, activation state, roles, and warehouse access remain unchanged.',
      'revoke-sessions': 'This signs the employee out on every device. They will need to sign in again.',
    };
    const action = this.action(); return action ? descriptions[action] : '';
  }
  private messageOf(error: unknown): string {
    const failure = error as { status?: number; error?: { detail?: string } };
    if (failure.status === 401) return 'Your session is no longer available. Sign in again.';
    if (failure.status === 403) return 'This action is no longer authorized. Refresh your access and try again.';
    if (failure.status === 404) return 'The employee or assignment is no longer available. Refresh the directory.';
    if (failure.status === 409) return failure.error?.detail ?? 'The account changed or is protected by an administration rule. Refresh and review its current state.';
    return failure.status === 400 ? (failure.error?.detail ?? 'The request was rejected. Check the supplied values.') : 'Employee information is temporarily unavailable. Try again.';
  }
}
