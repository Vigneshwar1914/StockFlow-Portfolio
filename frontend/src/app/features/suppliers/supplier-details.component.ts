import { MoneyAmountComponent } from '../../shared/money-amount.component';
import { humanizeStatus } from '../../shared/humanize-status';
import { formatMoney } from '../../shared/display-format';
import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { CommonModule, DatePipe } from '@angular/common';
import { Component, ElementRef, ViewChild, computed, inject, signal } from '@angular/core';
import { FormControl, ReactiveFormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { Subject, catchError, map, merge, of, startWith, switchMap, tap } from 'rxjs';
import { ApiFailure, classifyApiError } from '../../core/api/api-error';
import { AuthService } from '../../core/auth/auth.service';
import { canManageSuppliers, canReadSupplierOffers, canSeeSupplierGstin } from '../../core/auth/auth.models';
import { SupplierApiService } from './supplier-api.service';
import { SupplierAmendmentHistory, SupplierApprovalHistory, SupplierDetails } from './supplier.models';
import { supplierStatusClass, supplierStatusLabel } from './supplier-status';

type DetailsResult = { kind: 'loading' } | { kind: 'success'; supplier: SupplierDetails } | { kind: 'error'; error: unknown } | { kind: 'invalid-id' };
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

@Component({
  selector: 'app-supplier-details',
  imports: [MoneyAmountComponent, ContextBackButtonComponent, CommonModule, DatePipe, RouterLink, ReactiveFormsModule],
  templateUrl: './supplier-details.component.html',
  styleUrl: './supplier-details.component.scss',
})
export class SupplierDetailsComponent {
  readonly humanizeStatus = humanizeStatus;
  private readonly api = inject(SupplierApiService);
  private readonly route = inject(ActivatedRoute);
  private readonly auth = inject(AuthService);
  private readonly retryRequests = new Subject<void>();
  private currentSupplierId = '';

  readonly supplier = signal<SupplierDetails | null>(null);
  readonly loading = signal(true);
  readonly failure = signal<ApiFailure | null>(null);
  readonly canManage = computed(() => canManageSuppliers(this.auth.currentEmployee()));
  readonly canReadOffers = computed(() => canReadSupplierOffers(this.auth.currentEmployee()));
  readonly canSeeGstin = computed(() => canSeeSupplierGstin(this.auth.currentEmployee()));
  readonly canApprove = computed(() => this.auth.currentEmployee()?.roles.some((role) => role.role === 'SUPER_ADMIN') ?? false);
  readonly reason = new FormControl('', { nonNullable: true });
  readonly amendmentLegalName = new FormControl('', { nonNullable: true });
  readonly addressLine = new FormControl('', { nonNullable: true });
  readonly addressCity = new FormControl('', { nonNullable: true });
  readonly addressState = new FormControl('', { nonNullable: true });
  readonly addressPostal = new FormControl('', { nonNullable: true });
  readonly addressType = new FormControl('REGISTERED', { nonNullable: true });
  readonly contactName = new FormControl('', { nonNullable: true });
  readonly contactEmail = new FormControl('', { nonNullable: true });
  readonly contactDesignation = new FormControl('', { nonNullable: true });
  readonly contactPhone = new FormControl('', { nonNullable: true });
  readonly contactPrimary = new FormControl(false, { nonNullable: true });
  readonly selectedContactId = signal<string | null>(null);
  readonly selectedAddressId = signal<string | null>(null);
  readonly addressLine2 = new FormControl('', { nonNullable: true });
  readonly addressDefault = new FormControl(false, { nonNullable: true });
  readonly actionError = signal('');
  readonly actionNotice = signal('');
  readonly amendmentHistory = signal<SupplierAmendmentHistory[]>([]);
  readonly approvalHistory = signal<SupplierApprovalHistory[]>([]);
  @ViewChild('supplierTitle')
  set supplierTitle(element: ElementRef<HTMLHeadingElement> | undefined) {
    if (element && !this.headingFocused) {
      element.nativeElement.focus();
      this.headingFocused = true;
    }
  }
  private headingFocused = false;

  constructor() {
    merge(
      this.route.paramMap.pipe(
        map((params) => params.get('id') ?? ''),
        tap((id) => { this.currentSupplierId = id; }),
      ),
      this.retryRequests.pipe(map(() => this.currentSupplierId)),
    ).pipe(
      switchMap((id) => {
        this.headingFocused = false;
        this.supplier.set(null);
        if (!UUID.test(id)) return of<DetailsResult>({ kind: 'invalid-id' });
        return this.api.get(id).pipe(
          map((supplier): DetailsResult => ({ kind: 'success', supplier })),
          catchError((error: unknown) => of<DetailsResult>({ kind: 'error', error })),
          startWith<DetailsResult>({ kind: 'loading' }),
        );
      }),
      takeUntilDestroyed(),
    ).subscribe((result) => {
      if (result.kind === 'loading') {
        this.loading.set(true);
        this.failure.set(null);
      } else {
        this.loading.set(false);
        if (result.kind === 'success') {
          this.supplier.set(result.supplier);
          this.failure.set(null);
        } else if (result.kind === 'invalid-id') {
          this.failure.set({ kind: 'not-found', status: 404, title: 'Not Found', message: 'The requested supplier record was not found.', detail: null, optimisticVersionConflict: false });
        } else {
          this.failure.set(classifyApiError(result.error));
        }
      }
    });
  }

  retry(): void {
    this.retryRequests.next();
  }

  refresh(): void { if (this.currentSupplierId) this.retryRequests.next(); }
  submit(): void { const s=this.supplier(); if (!s) return; this.run(this.api.submit(s.id,s.version)); }
  loadApprovalHistory():void{const s=this.supplier();if(s)this.api.approvalHistory(s.id).subscribe({next:items=>this.approvalHistory.set(items),error:e=>this.actionError.set(e?.error?.detail??'Approval history could not be loaded.')});}
  withdrawSubmission():void{const s=this.supplier();if(!s||!this.reason.value.trim())return;this.run(this.api.withdrawSubmission(s.id,{expectedVersion:s.version,reason:this.reason.value.trim()}));}
  canWithdrawSubmission():boolean{const employeeId=this.auth.currentEmployee()?.id;return !!employeeId&&this.approvalHistory().some((item)=>item.makerId===employeeId&&item.submittedVersion===this.supplier()?.version&&item.decision==='SUBMITTED');}
  decide(decision:'APPROVED'|'REJECTED'|'RETURNED'): void { const s=this.supplier(); if (!s || !this.reason.value.trim()) return; this.run(this.api.decide(s.id,s.version,decision,this.reason.value.trim())); }
  transition(action:'suspensions'|'reinstatements'|'archivals'|'restorations'): void { const s=this.supplier(); if (!s || !this.reason.value.trim()) return; this.run(this.api.transition(s.id,action,{expectedVersion:s.version,reason:this.reason.value.trim()})); }
  addContact(): void { const s=this.supplier(); if (!s || !this.contactName.value.trim()) return; this.api.addContact(s.id,{name:this.contactName.value.trim(),designation:null,email:this.contactEmail.value.trim()||null,phone:null,primary:s.contacts.length===0}).subscribe({next:()=>{this.actionNotice.set('Contact saved.');this.contactName.setValue('');this.contactEmail.setValue('');this.refresh();},error:(e)=>this.actionError.set(e?.error?.detail??'Contact could not be saved.')}); }
  editContact(c:SupplierDetails['contacts'][number]):void{this.selectedContactId.set(c.id);this.contactName.setValue(c.name);this.contactEmail.setValue(c.email??'');this.contactDesignation.setValue(c.designation??'');this.contactPhone.setValue(c.phone??'');this.contactPrimary.setValue(c.primary);}
  saveContact(id:string):void{const s=this.supplier();if(!s||!this.contactName.value.trim())return;this.api.replaceContact(s.id,id,{name:this.contactName.value.trim(),designation:this.contactDesignation.value.trim()||null,email:this.contactEmail.value.trim()||null,phone:this.contactPhone.value.trim()||null,primary:this.contactPrimary.value}).subscribe({next:()=>{this.actionNotice.set('Contact history updated.');this.selectedContactId.set(null);this.refresh();},error:e=>this.actionError.set(e?.error?.detail??'Contact could not be updated.')});}
  deactivateContact(id:string):void{const s=this.supplier();if(!s||!this.reason.value.trim())return;this.api.deactivateContact(s.id,id,this.reason.value.trim()).subscribe({next:()=>{this.actionNotice.set('Contact deactivated; its history was retained.');this.refresh();},error:e=>this.actionError.set(e?.error?.detail??'Contact could not be deactivated.')});}
  editAddress(a:SupplierDetails['addresses'][number]):void{this.selectedAddressId.set(a.id);this.addressLine.setValue(a.line1);this.addressLine2.setValue(a.line2??'');this.addressCity.setValue(a.city);this.addressState.setValue(a.state);this.addressPostal.setValue(a.postalCode);this.addressDefault.setValue(a.defaultAddress);}
  saveAddress(a:SupplierDetails['addresses'][number]):void{const s=this.supplier();if(!s)return;this.api.replaceAddress(s.id,a.id,{type:a.type,line1:this.addressLine.value.trim(),line2:this.addressLine2.value.trim()||null,city:this.addressCity.value.trim(),state:this.addressState.value.trim(),postalCode:this.addressPostal.value.trim(),defaultAddress:this.addressDefault.value}).subscribe({next:()=>{this.actionNotice.set('Address history updated.');this.selectedAddressId.set(null);this.refresh();},error:e=>this.actionError.set(e?.error?.detail??'Address could not be updated.')});}
  deactivateAddress(id:string):void{const s=this.supplier();if(!s||!this.reason.value.trim())return;this.api.deactivateAddress(s.id,id,this.reason.value.trim()).subscribe({next:()=>{this.actionNotice.set('Address deactivated; its history was retained.');this.refresh();},error:e=>this.actionError.set(e?.error?.detail??'Address could not be deactivated.')});}
  addAddress(): void { const s=this.supplier(); if (!s || !this.addressLine.value.trim() || !this.addressCity.value.trim() || !this.addressState.value.trim() || !this.addressPostal.value.trim()) return; this.api.addAddress(s.id,{type:this.addressType.value,line1:this.addressLine.value.trim(),line2:this.addressLine2.value.trim()||null,city:this.addressCity.value.trim(),state:this.addressState.value.trim(),postalCode:this.addressPostal.value.trim(),defaultAddress:this.addressDefault.value||this.addressType.value==='REGISTERED'}).subscribe({next:()=>{this.actionNotice.set('Address saved.');this.refresh();},error:(e)=>this.actionError.set(e?.error?.detail??'Address could not be saved.')}); }
  proposeAmendment(): void { const s=this.supplier(); if (!s || !this.reason.value.trim()) return; const body:Record<string,unknown>={expectedVersion:s.version,legalName:this.amendmentLegalName.value.trim()||undefined,reason:this.reason.value.trim()}; if(this.addressLine.value.trim()&&this.addressCity.value.trim()&&this.addressState.value.trim()&&this.addressPostal.value.trim()) body['registeredAddress']={line1:this.addressLine.value.trim(),line2:null,city:this.addressCity.value.trim(),state:this.addressState.value.trim(),postalCode:this.addressPostal.value.trim()}; this.api.submitAmendment(s.id,body).subscribe({next:()=>{this.actionNotice.set('Amendment submitted for independent review.');this.api.amendments(s.id).subscribe((items)=>this.amendmentHistory.set(items));},error:(e)=>this.actionError.set(e?.error?.detail??'Amendment could not be submitted.')}); }
  decideAmendment(id:string,decision:'APPROVED'|'REJECTED'):void{const s=this.supplier();if(!s||!this.reason.value.trim())return;this.api.decideAmendment(s.id,id,decision,this.reason.value.trim()).subscribe({next:r=>{this.supplier.set(r);this.actionNotice.set(`Amendment ${decision.toLowerCase()}.`);this.api.amendments(s.id).subscribe(items=>this.amendmentHistory.set(items));},error:e=>this.actionError.set(e?.error?.detail??'Amendment review could not be completed.')});}
  amendmentPending(id:string):boolean{const rows=this.amendmentHistory().filter((item)=>item.amendmentId===id);return rows.at(-1)?.action==='SUBMITTED';}
  loadAmendments():void{const s=this.supplier();if(s)this.api.amendments(s.id).subscribe({next:items=>this.amendmentHistory.set(items),error:e=>this.actionError.set(e?.error?.detail??'Amendment history could not be loaded.')});}
  private run(request: import('rxjs').Observable<SupplierDetails>): void { this.actionError.set(''); this.actionNotice.set(''); request.subscribe({next:(updated)=>{this.supplier.set(updated);this.reason.setValue('');this.actionNotice.set('Supplier workflow updated.');},error:(e)=>this.actionError.set(e?.error?.detail??'The workflow action could not be completed. Reload and check permissions.')}); }

  statusLabel(status: SupplierDetails['lifecycleStatus']): string { return supplierStatusLabel(status); }
  statusClass(status: SupplierDetails['lifecycleStatus']): string { return supplierStatusClass(status); }
  supplierName(supplier: SupplierDetails): string { return supplier.legalName?.trim() || supplier.tradingName?.trim() || 'Unnamed supplier'; }
  supplierType(type: string | null): string { return type ? humanizeStatus(type) : 'Not provided'; }
  registrationLabel(status: string): string { return status === 'REGISTERED' ? 'Registered' : status === 'UNREGISTERED' ? 'Unregistered' : 'Not configured'; }
  addressLabel(address: SupplierDetails['addresses'][number]): string { return [address.line1, address.line2, address.city, address.state, address.postalCode, address.countryCode].filter(Boolean).join(', '); }
  minimumOrderLabel(value: string | number | null): string { return value == null ? 'Not provided' : formatMoney(value); }
}
