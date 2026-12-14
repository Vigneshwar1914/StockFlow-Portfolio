import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { ActionDialogs } from '../../shared/action-dialog';
import { CommonModule } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { Customer, CustomerApiService, CustomerWrite } from './customer-api.service';
import { humanizeStatus } from '../../shared/humanize-status';

@Component({
  selector: 'app-customer-form',
  standalone: true,
  imports: [ContextBackButtonComponent, CommonModule, ReactiveFormsModule, RouterLink],
  templateUrl: './customer-form.component.html',
  styleUrl: './customer-form.component.scss',
})
export class CustomerFormComponent {
  readonly statusLabel = humanizeStatus;
  private readonly dialogs = inject(ActionDialogs);
  private readonly api = inject(CustomerApiService);
  private readonly fb = inject(FormBuilder);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  readonly mode = this.route.snapshot.routeConfig?.path?.endsWith('/new') ? 'create' : 'edit';
  readonly id = this.route.snapshot.paramMap.get('id');
  readonly title = computed(() => (this.mode === 'create' ? 'Add customer' : 'Edit customer'));
  readonly customer = signal<Customer | null>(null);
  readonly loading = signal(false);
  readonly saving = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly uncertain = signal(false);
  private readonly completed = signal(false);
  readonly form = this.fb.nonNullable.group({
    legalName: ['', [Validators.required, Validators.maxLength(200)]],
    contactName: [''],
    email: ['', [Validators.email, Validators.maxLength(254)]],
    phone: ['', [Validators.pattern(/^[+0-9() .-]{7,32}$/)]],
    gstin: ['', [Validators.pattern(/^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$/)]],
    paymentTerms: ['', [Validators.maxLength(500)]],
    billingLine1: ['', Validators.required],
    billingLine2: [''],
    billingCity: ['', Validators.required],
    billingState: ['', Validators.required],
    billingPostalCode: ['', Validators.required],
    shippingLine1: ['', Validators.required],
    shippingLine2: [''],
    shippingCity: ['', Validators.required],
    shippingState: ['', Validators.required],
    shippingPostalCode: ['', Validators.required],
  });
  constructor() {
    if (this.mode === 'edit' && this.id) this.load();
  }
  load(): void {
    if (!this.id) return;
    this.loading.set(true);
    this.error.set('');
    this.api.get(this.id).subscribe({
      next: (c) => {
        this.customer.set(c);
        this.form.patchValue(this.writeValue(c));
        this.form.markAsPristine();
        this.loading.set(false);
      },
      error: (e) => {
        this.error.set(e?.error?.detail ?? 'Customer could not be loaded.');
        this.loading.set(false);
      },
    });
  }
  private writeValue(c: Customer) {
    return {
      legalName: c.legalName,
      contactName: c.contactName ?? '',
      email: c.email ?? '',
      phone: c.phone ?? '',
      gstin: c.gstin ?? '',
      paymentTerms: c.paymentTerms ?? '',
      billingLine1: c.billingLine1,
      billingLine2: c.billingLine2 ?? '',
      billingCity: c.billingCity,
      billingState: c.billingState,
      billingPostalCode: c.billingPostalCode,
      shippingLine1: c.shippingLine1,
      shippingLine2: c.shippingLine2 ?? '',
      shippingCity: c.shippingCity,
      shippingState: c.shippingState,
      shippingPostalCode: c.shippingPostalCode,
    };
  }
  private payload(): CustomerWrite {
    const v = this.form.getRawValue();
    return {
      ...v,
      legalName: v.legalName.trim(),
      contactName: v.contactName.trim() || null,
      email: v.email.trim() || null,
      phone: v.phone.trim() || null,
      gstin: v.gstin.trim().toUpperCase() || null,
      paymentTerms: v.paymentTerms.trim() || null,
      billingLine1: v.billingLine1.trim(),
      billingLine2: v.billingLine2.trim() || null,
      billingCity: v.billingCity.trim(),
      billingState: v.billingState.trim(),
      billingPostalCode: v.billingPostalCode.trim(),
      shippingLine1: v.shippingLine1.trim(),
      shippingLine2: v.shippingLine2.trim() || null,
      shippingCity: v.shippingCity.trim(),
      shippingState: v.shippingState.trim(),
      shippingPostalCode: v.shippingPostalCode.trim(),
    };
  }
  save(): void {
    this.form.markAllAsTouched();
    if (this.form.invalid || this.saving() || this.uncertain()) return;
    this.saving.set(true);
    this.error.set('');
    const body = this.payload();
    if (this.mode === 'create')
      this.api.create(body).subscribe({
        next: (c) => {
          this.saving.set(false);
          this.completed.set(true);
          void this.router.navigateByUrl(`/customers/${c.id}`);
        },
        error: (e) => {
          this.saving.set(false);
          this.error.set(e?.error?.detail ?? 'Customer could not be created.');
          if (e?.status === 0) {
            this.uncertain.set(true);
            this.notice.set(
              'The create response was lost. Check the server customer list before another submission.',
            );
          } else if (e?.status === 409) this.form.controls.legalName.setErrors({ duplicate: true });
        },
      });
    else {
      const current = this.customer();
      if (!current || !this.id) return;
      this.api.update(this.id, { ...body, expectedVersion: current.version }).subscribe({
        next: (c) => {
          this.customer.set(c);
          this.saving.set(false);
          this.completed.set(true);
          void this.router.navigateByUrl(`/customers/${c.id}`);
        },
        error: (e) => {
          this.saving.set(false);
          this.error.set(e?.error?.detail ?? 'Customer could not be updated.');
          if (e?.status === 0) {
            this.uncertain.set(true);
            this.api.get(current.id).subscribe({
              next: (latest) => {
                this.customer.set(latest);
                if (this.sameAsForm(latest)) {
                  this.completed.set(true);
                  void this.router.navigateByUrl(`/customers/${latest.id}`);
                } else {
                  this.uncertain.set(false);
                  this.notice.set(
                    'The latest server version was checked. Your edits are preserved; review them before saving again.',
                  );
                }
              },
              error: () =>
                this.notice.set(
                  'The update result is uncertain and could not be verified. This form remains locked to prevent duplicate writes.',
                ),
            });
          } else if (e?.status === 409)
            this.notice.set(
              'This customer changed or is not editable in its current status. Reload the latest record before trying again.',
            );
        },
      });
    }
  }
  private sameAsForm(c: Customer): boolean {
    const a = this.payload(),
      b = this.writeValue(c);
    return Object.keys(a).every((k) => a[k as keyof CustomerWrite] === b[k as keyof CustomerWrite]);
  }
  verifyCreate(): void {
    this.loading.set(true);
    this.api
      .list({ search: this.form.controls.legalName.value.trim(), page: 0, size: 100 })
      .subscribe({
        next: (r) => {
          const exact = r.content.find(
            (c) =>
              c.legalName.trim().toLowerCase() ===
              this.form.controls.legalName.value.trim().toLowerCase(),
          );
          this.loading.set(false);
          if (exact) {
            this.completed.set(true);
            void this.router.navigateByUrl(`/customers/${exact.id}`);
          } else {
            this.uncertain.set(false);
            this.notice.set('No matching customer was found. You can submit again.');
          }
        },
        error: (e) => {
          this.loading.set(false);
          this.error.set(
            e?.error?.detail ?? 'Could not verify the customer list. Submission remains blocked.',
          );
        },
      });
  }
  canDeactivate(): boolean | Promise<boolean> {
    return (
      this.completed() ||
      !this.form.dirty ||
      this.dialogs.discard('Discard your unsaved customer changes?')
    );
  }
  invalid(name: keyof typeof this.form.controls): boolean {
    const c = this.form.controls[name];
    return c.invalid && (c.touched || this.form.touched);
  }
}
