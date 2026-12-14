import { humanizeStatus } from '../../shared/humanize-status';
import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { CommonModule } from '@angular/common';
import { AfterViewInit, Component, ElementRef, HostListener, ViewChild, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { Subject, catchError, debounceTime, distinctUntilChanged, map, of, startWith, switchMap } from 'rxjs';
import { ApiFailure, classifyApiError } from '../../core/api/api-error';
import { AuthService } from '../../core/auth/auth.service';
import { canManageSuppliers, canSeeSupplierGstin } from '../../core/auth/auth.models';
import { SupplierApiService } from './supplier-api.service';
import { SupplierLifecycleStatus, SupplierPage, SupplierQuery, SupplierSummary } from './supplier.models';
import { SUPPLIER_STATUSES, supplierStatusClass, supplierStatusLabel } from './supplier-status';

type PageResult = { kind: 'loading' } | { kind: 'success'; page: SupplierPage } | { kind: 'error'; error: unknown };

@Component({
  selector: 'app-supplier-list',
  imports: [ContextBackButtonComponent, CommonModule, ReactiveFormsModule, RouterLink],
  templateUrl: './supplier-list.component.html',
  styleUrl: './supplier-list.component.scss',
})
export class SupplierListComponent implements AfterViewInit {
  readonly humanizeStatus = humanizeStatus;
  private readonly api = inject(SupplierApiService);
  private readonly auth = inject(AuthService);
  private readonly requests = new Subject<SupplierQuery>();
  private readonly mobileViewport = signal(this.isMobileViewport());

  readonly statuses = SUPPLIER_STATUSES;
  readonly searchControl = new FormControl('', { nonNullable: true });
  readonly statusControl = new FormControl<SupplierLifecycleStatus | ''>('');
  readonly gstinControl = new FormControl('', { nonNullable: true });
  readonly pageData = signal<SupplierPage | null>(null);
  readonly loading = signal(true);
  readonly failure = signal<ApiFailure | null>(null);
  readonly page = signal(0);
  readonly pageSize = computed(() => this.mobileViewport() ? 5 : 25);
  readonly canSeeGstin = computed(() => canSeeSupplierGstin(this.auth.currentEmployee()));
  readonly canManage = computed(() => canManageSuppliers(this.auth.currentEmployee()));
  @ViewChild('supplierTitle') private supplierTitle?: ElementRef<HTMLHeadingElement>;
  readonly total = computed(() => this.pageData()?.totalElements ?? 0);
  readonly pageCount = computed(() => Math.max(1, Math.ceil(this.total() / this.pageSize())));
  readonly firstItem = computed(() => this.total() === 0 ? 0 : this.page() * this.pageSize() + 1);
  readonly lastItem = computed(() => Math.min((this.page() + 1) * this.pageSize(), this.total()));
  hasFilters(): boolean {
    return !!this.searchControl.value.trim() || !!this.statusControl.value || (this.canSeeGstin() && !!this.gstinControl.value.trim());
  }

  constructor() {
    this.requests.pipe(
      switchMap((query) => this.api.list(query).pipe(
        map((page): PageResult => ({ kind: 'success', page })),
        catchError((error: unknown) => of<PageResult>({ kind: 'error', error })),
        startWith<PageResult>({ kind: 'loading' }),
      )),
      takeUntilDestroyed(),
    ).subscribe((result) => {
      if (result.kind === 'loading') {
        this.loading.set(true);
        this.failure.set(null);
      } else if (result.kind === 'success') {
        this.loading.set(false);
        this.failure.set(null);
        this.pageData.set(result.page);
        this.page.set(result.page.page);
      } else {
        this.loading.set(false);
        this.failure.set(classifyApiError(result.error));
      }
    });

    this.searchControl.valueChanges.pipe(debounceTime(300), distinctUntilChanged(), takeUntilDestroyed())
      .subscribe(() => this.applyFilters());
    this.statusControl.valueChanges.pipe(distinctUntilChanged(), takeUntilDestroyed())
      .subscribe(() => this.applyFilters());
    this.gstinControl.valueChanges.pipe(debounceTime(300), distinctUntilChanged(), takeUntilDestroyed())
      .subscribe(() => this.applyFilters());
  }

  ngOnInit(): void { this.loadPage(); }

  ngAfterViewInit(): void { this.supplierTitle?.nativeElement.focus(); }

  @HostListener('window:resize')
  updateViewport(): void {
    const mobile = this.isMobileViewport();
    if (mobile === this.mobileViewport()) return;
    this.mobileViewport.set(mobile);
    this.page.set(0);
    this.loadPage();
  }

  loadPage(): void {
    const gstin = this.canSeeGstin() ? this.gstinControl.value.trim().toUpperCase() : '';
    this.requests.next({
      search: this.searchControl.value.trim() || undefined,
      lifecycleStatus: this.statusControl.value || undefined,
      ...(gstin ? { gstin } : {}),
      page: this.page(),
      size: this.pageSize(),
    });
  }

  applyFilters(): void {
    this.page.set(0);
    this.loadPage();
  }

  clearFilters(): void {
    this.searchControl.setValue('', { emitEvent: false });
    this.statusControl.setValue('', { emitEvent: false });
    this.gstinControl.setValue('', { emitEvent: false });
    this.page.set(0);
    this.loadPage();
  }

  movePage(delta: number): void {
    const next = this.page() + delta;
    if (next < 0 || next >= this.pageCount()) return;
    this.page.set(next);
    this.loadPage();
  }

  statusLabel(status: SupplierLifecycleStatus): string { return supplierStatusLabel(status); }
  statusClass(status: SupplierLifecycleStatus): string { return supplierStatusClass(status); }
  supplierName(supplier: SupplierSummary): string { return supplier.legalName?.trim() || supplier.tradingName?.trim() || 'Unnamed supplier'; }
  registrationLabel(status: string): string { return status === 'REGISTERED' ? 'Registered' : status === 'UNREGISTERED' ? 'Unregistered' : 'Not configured'; }
  leadTimeLabel(days: number | null): string { return days === null ? 'Not provided' : `${days} days`; }
  private isMobileViewport(): boolean {
    if (typeof window === 'undefined') return false;
    return typeof window.matchMedia === 'function' ? window.matchMedia('(max-width: 760px)').matches : window.innerWidth <= 760;
  }
}
