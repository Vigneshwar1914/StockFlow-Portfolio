import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { CommonModule } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { ActionDialogs } from '../../shared/action-dialog';
import { SupplierApiService } from './supplier-api.service';
import { SupplierWrite } from './supplier.models';

@Component({
  selector: 'app-supplier-form', imports: [ContextBackButtonComponent, CommonModule, ReactiveFormsModule, RouterLink],
  template: `<main class="supplier-form-page"><header><div><p class="eyebrow">GLOBAL DIRECTORY</p><h1>{{ editing ? 'Edit supplier' : 'Add supplier' }}</h1><p>Maintain the supplier record using the approved master data fields.</p></div><app-context-back-button></app-context-back-button></header>
    @if (error()) { <p class="form-alert" role="alert">{{ error() }}</p> } @if (saved()) { <p class="form-success" role="status">Supplier saved. <a [routerLink]="['/suppliers', id]">Open supplier record</a></p> }
    <form [formGroup]="form" (ngSubmit)="save()" novalidate><section class="form-card"><h2>Supplier identity</h2><div class="form-grid">
      <label>Legal name<input formControlName="legalName" maxlength="200" autocomplete="organization"></label><label>Trading name<input formControlName="tradingName" maxlength="200"></label>
      <label>Supplier type<select formControlName="supplierType"><option value="">Select type</option><option value="MANUFACTURER">Manufacturer</option><option value="DISTRIBUTOR">Distributor</option><option value="WHOLESALER">Wholesaler</option><option value="SERVICE_PROVIDER">Service provider</option><option value="OTHER">Other</option></select></label>
      <label>GST registration<select formControlName="gstRegistrationStatus"><option value="UNCONFIGURED">Not configured</option><option value="REGISTERED">Registered</option><option value="UNREGISTERED">Unregistered</option></select></label>
      @if (form.controls.gstRegistrationStatus.value === 'REGISTERED') { <label>GSTIN<input formControlName="gstin" maxlength="15" autocomplete="off"><small>Validated by the server for supported format and check digit.</small></label> }
      <label>Lead time (days)<input type="number" min="0" formControlName="leadTimeDays"></label><label>Description<input formControlName="description" maxlength="2000"></label>
    </div></section><section class="form-card"><h2>Commercial terms</h2><div class="form-grid">
      <label>Payment terms<select formControlName="paymentTermType"><option value="">Not provided</option><option value="ADVANCE">Advance</option><option value="IMMEDIATE">Immediate</option><option value="CREDIT">Credit</option></select></label>
      @if (form.controls.paymentTermType.value === 'CREDIT') { <label>Credit days<input type="number" min="1" formControlName="creditDays"></label> }
      <label>Minimum order value (INR)<input inputmode="decimal" formControlName="minimumOrderValue"></label><label class="wide">Internal notes<textarea rows="3" maxlength="2000" formControlName="internalNotes"></textarea></label>
    </div></section><footer><button class="secondary" type="button" routerLink="/suppliers">Cancel</button><button class="primary" type="submit" [disabled]="saving() || form.invalid">{{ saving() ? 'Saving…' : 'Save draft' }}</button></footer></form></main>`,
  styles: [`.supplier-form-page{max-width:880px;margin:auto;display:grid;gap:16px;color:var(--sf-ink)}header{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:12px}header h1{margin:0;font:700 28px/1.2 var(--sf-display)}header p{color:var(--sf-muted)}.eyebrow{font-size:10px;letter-spacing:.1em}.back-link{color:var(--sf-pine);font-size:12px}.form-card{background:var(--sf-paper);border:1px solid var(--sf-hairline);border-radius:6px;padding:20px}.form-card h2{margin:0 0 16px;font:600 16px var(--sf-display)}.form-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:14px}.form-grid label{display:grid;gap:6px;font-size:12px;font-weight:600;color:var(--sf-muted)}input,select,textarea{min-width:0;width:100%;box-sizing:border-box;border:1px solid var(--sf-hairline);border-radius:4px;background:var(--sf-stone);padding:10px;color:var(--sf-ink);font:400 14px inherit}textarea{resize:vertical}.wide{grid-column:1/-1}small{font-size:11px;font-weight:400}.form-alert,.form-success{padding:12px;border-radius:5px;background:#fbf7ec}.form-alert{color:var(--sf-rust)}.form-success{color:var(--sf-pine)}footer{display:flex;justify-content:flex-end;gap:10px}.primary,.secondary{min-height:44px;padding:8px 16px;border-radius:4px;font-weight:600;cursor:pointer}.primary{background:var(--sf-pine);border:1px solid var(--sf-pine);color:white}.primary:disabled{opacity:.5}.secondary{background:white;border:1px solid var(--sf-hairline)}@media(max-width:600px){.form-grid{grid-template-columns:1fr}.wide{grid-column:auto}.form-card{padding:15px}header h1{font-size:24px}}`],
})
export class SupplierFormComponent {
  private readonly dialogs = inject(ActionDialogs);
  private readonly fb = inject(FormBuilder);
  private readonly api = inject(SupplierApiService);
  private readonly route = inject(ActivatedRoute);
  readonly id = this.route.snapshot.paramMap.get('id') ?? '';
  readonly editing = !!this.id;
  readonly saving = signal(false); readonly saved = signal(false); readonly error = signal('');
  private version = 0;
  readonly form = this.fb.nonNullable.group({
    legalName: ['', [Validators.maxLength(200)]], tradingName: ['', [Validators.maxLength(200)]], supplierType: [''],
    gstRegistrationStatus: ['UNCONFIGURED'], gstin: [''], description: ['', [Validators.maxLength(2000)]],
    paymentTermType: [''], creditDays: [0], leadTimeDays: [0], minimumOrderValue: [''], internalNotes: ['', [Validators.maxLength(2000)]],
  });
  constructor() { if (this.id) this.api.get(this.id).subscribe({ next: (r) => { this.version=r.version; this.form.patchValue({ legalName:r.legalName??'',tradingName:r.tradingName??'',supplierType:r.supplierType??'',gstRegistrationStatus:r.gstRegistrationStatus,gstin:r.gstin??'',description:r.description??'',paymentTermType:r.paymentTermType??'',creditDays:r.creditDays??0,leadTimeDays:r.leadTimeDays??0,minimumOrderValue:r.minimumOrderValue===null?'':String(r.minimumOrderValue),internalNotes:r.internalNotes??'' }); }, error: () => this.error.set('Unable to load this supplier. Retry from the supplier record.') }); }
  canDeactivate(): boolean | Promise<boolean> {
    if (this.saving()) return false;
    return this.saved() || !this.form.dirty || this.dialogs.discard('Discard unsaved supplier changes?');
  }
  save(): void {
    if (this.form.invalid || this.saving()) return;
    const v=this.form.getRawValue(); const body: SupplierWrite={...v,legalName:v.legalName||null,tradingName:v.tradingName||null,supplierType:v.supplierType||null,gstin:v.gstRegistrationStatus==='REGISTERED'?v.gstin.toUpperCase():null,description:v.description||null,paymentTermType:v.paymentTermType||null,creditDays:v.paymentTermType==='CREDIT'?Number(v.creditDays):null,leadTimeDays:Number(v.leadTimeDays)||null,minimumOrderValue:v.minimumOrderValue||null,internalNotes:v.internalNotes||null};
    this.saving.set(true); this.error.set('');
    const request=this.id?this.api.update(this.id,{...body,expectedVersion:this.version}):this.api.create(body);
    request.subscribe({next:()=>{this.saved.set(true);this.saving.set(false);},error:(e)=>{this.error.set(e?.error?.detail??'Supplier could not be saved. Review the fields and current permissions.');this.saving.set(false);}});
  }
}
