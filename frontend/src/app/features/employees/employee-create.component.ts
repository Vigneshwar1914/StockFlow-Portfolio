import { humanizeStatus } from '../../shared/humanize-status';
import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { ActionDialogs } from '../../shared/action-dialog';
import { Component, HostListener, computed, inject, signal } from '@angular/core';
import { ReactiveFormsModule, FormBuilder, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { catchError, concatMap, finalize, from, of, toArray } from 'rxjs';
import { EmployeeApiService, EmployeeCreate, EmployeeRecord, EmployeeRole } from './employee-api.service';
import { WarehouseApiService } from '../warehouses/warehouse-api.service';
import { focusEmployeeDialog, restoreEmployeeFocus, trapEmployeeDialogTab } from './employee-dialog-focus';

interface InitialAssignment { role: Exclude<EmployeeRole, 'SUPER_ADMIN'>; warehouseId: string }
const SCOPED_ROLES: InitialAssignment['role'][] = ['INVENTORY_MANAGER', 'PROCUREMENT_MANAGER', 'WAREHOUSE_STAFF', 'SALES_MANAGER', 'AUDITOR'];

@Component({ selector: 'app-employee-create', imports: [ContextBackButtonComponent, ReactiveFormsModule, RouterLink], templateUrl: './employee-create.component.html', styleUrl: './employee-create.component.scss' })
export class EmployeeCreateComponent {
  readonly humanizeStatus = humanizeStatus;
  private readonly dialogs = inject(ActionDialogs);
  private readonly api = inject(EmployeeApiService);
  private readonly warehousesApi = inject(WarehouseApiService);
  private readonly router = inject(Router);
  readonly form = inject(FormBuilder).nonNullable.group({
    employeeCode: ['', [Validators.required, Validators.pattern(/.*\S.*/), Validators.maxLength(32)]],
    email: ['', [Validators.required, Validators.email, Validators.maxLength(254)]],
    firstName: ['', [Validators.required, Validators.pattern(/.*\S.*/), Validators.maxLength(100)]],
    lastName: ['', [Validators.maxLength(100)]], phone: ['', [Validators.maxLength(32)]], designation: ['', [Validators.maxLength(100)]],
  });
  readonly warehouses = signal<{id:string;warehouseCode:string;name:string}[]>([]);
  readonly selectedWarehouses = signal<string[]>([]);
  readonly assignments = signal<InitialAssignment[]>([]);
  readonly makeSuperAdmin = signal(false);
  readonly loadingWarehouses = signal(false);
  readonly busy = signal(false);
  readonly checkingAccount = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly created = signal<EmployeeRecord | null>(null);
  readonly existingMatch = signal<EmployeeRecord|null>(null);
  readonly invitationRequested = signal(false);
  readonly invitationOutcomeUnknown = signal(false);
  readonly showReview = signal(false);
  readonly showInvitationReview = signal(false);
  readonly uncertain = signal(false);
  readonly formDirty = computed(() => this.form.dirty || this.selectedWarehouses().length > 0 || this.assignments().length > 0 || this.makeSuperAdmin());
  private trigger:HTMLElement|null=null;
  readonly scopedRoles = SCOPED_ROLES;

  constructor() {
    this.form.controls.email.valueChanges.subscribe(()=>{if(this.existingMatch())this.existingMatch.set(null);});
    this.loadingWarehouses.set(true);
    this.warehousesApi.listAll().pipe(finalize(()=>this.loadingWarehouses.set(false)),catchError(()=>of(null)))
      .subscribe(rows=>{if(rows)this.warehouses.set(rows.filter(w=>w.lifecycleStatus==='DRAFT'||w.lifecycleStatus==='ACTIVE').map(({id,warehouseCode,name})=>({id,warehouseCode,name})));});
  }

  warehouseLabel(id:string):string { const w=this.warehouses().find(item=>item.id===id); return w ? `${w.warehouseCode} · ${w.name}` : id; }
  selectedWarehouseSummary():string{return this.selectedWarehouses().length?this.selectedWarehouses().map(id=>this.warehouseLabel(id)).join(', '):'None';}
  initialRoleSummary():string{const entries=this.assignments().map(a=>`${humanizeStatus(a.role)} · ${this.warehouseLabel(a.warehouseId)}`);if(this.makeSuperAdmin())entries.push('Super Admin · global');return entries.join('; ')||'None';}
  toggleWarehouse(id:string,checked:boolean):void { this.selectedWarehouses.update(ids=>checked?[...new Set([...ids,id])]:ids.filter(value=>value!==id)); }
  addAssignment():void { const warehouseId=this.selectedWarehouses()[0]; if(!warehouseId||!this.scopedRoles.length)return; this.assignments.update(items=>[...items,{role:'WAREHOUSE_STAFF',warehouseId}]); }
  setAssignmentRole(index:number,role:InitialAssignment['role']):void { this.assignments.update(items=>items.map((item,i)=>i===index?{...item,role}:item)); }
  setAssignmentWarehouse(index:number,warehouseId:string):void { this.assignments.update(items=>items.map((item,i)=>i===index?{...item,warehouseId}:item)); }
  removeAssignment(index:number):void { this.assignments.update(items=>items.filter((_,i)=>i!==index)); }
  get duplicateAssignments():boolean { const keys=this.assignments().map(a=>`${a.role}:${a.warehouseId}`); return new Set(keys).size!==keys.length; }
  canDeactivate(): boolean | Promise<boolean> { return !this.busy() && (!!this.created() || !this.formDirty() || this.dialogs.discard('Discard this employee draft?')); }

  reviewCreation():void {
    this.form.markAllAsTouched();
    if(this.busy()||this.created()||this.existingMatch()||this.form.invalid||this.duplicateAssignments)return;
    const roles=[...this.assignments().map(a=>a.role),...(this.makeSuperAdmin()?['SUPER_ADMIN' as const]:[])];
    if(roles.includes('AUDITOR')&&roles.length>1){this.error.set('Auditor access cannot be combined with another role.');return;}
    if(this.assignments().some(a=>!this.selectedWarehouses().includes(a.warehouseId))){this.error.set('Choose each warehouse in the warehouse scope list before assigning a role.');return;}
    this.trigger=document.activeElement instanceof HTMLElement?document.activeElement:null;this.error.set('');this.showReview.set(true);focusEmployeeDialog();
  }
  cancelReview():void{if(!this.busy()){this.showReview.set(false);restoreEmployeeFocus(this.trigger);this.trigger=null;}}
  confirmCreate():void {
    if(this.busy()||this.created()||this.existingMatch()||this.form.invalid||this.duplicateAssignments)return;
    this.busy.set(true);this.error.set('');this.notice.set('');this.uncertain.set(false);
    const value=this.form.getRawValue();
    const payload:EmployeeCreate={employeeCode:value.employeeCode.trim().toUpperCase(),email:value.email.trim(),firstName:value.firstName.trim(),lastName:value.lastName.trim()||null,phone:value.phone.trim()||null,designation:value.designation.trim()||null};
    this.api.create(payload).pipe(catchError(error=>{
      this.busy.set(false);this.error.set(this.messageOf(error)); this.uncertain.set(true); return of(null);
    })).subscribe(employee=>{
      if(!employee)return;
      this.showReview.set(false);this.created.set(employee); this.form.markAsPristine();this.trigger=null;queueMicrotask(()=>document.querySelector<HTMLElement>('#created-title')?.focus());
      this.applyInitialAssignments(employee);
    });
  }

  checkAccount():void {
    const email=this.form.controls.email.value.trim(); if(!email||this.checkingAccount())return;
    this.checkingAccount.set(true); this.error.set('');
    this.api.list({search:email,page:0,size:25}).pipe(finalize(()=>this.checkingAccount.set(false)),catchError(()=>of(null)))
      .subscribe(page=>{
        if(!page){this.error.set('The account lookup could not be completed. Do not submit creation again until you can verify the directory.');return;}
        const match=page.items.find(item=>item.email.toLocaleLowerCase()===email.toLocaleLowerCase());
        if(match){this.existingMatch.set(match);this.uncertain.set(false);this.notice.set('An exact email match exists. It may be the result of the earlier request or an existing account; no account or assignment changes were made. Review the match or change the email before creating.');}
        else{this.existingMatch.set(null);this.uncertain.set(false);this.notice.set('No exact email match is currently visible. Check the directory again if the earlier request may still be processing before retrying creation.');}
      });
  }

  requestInvitation():void {
    const employee=this.created(); if(!employee||this.busy()||employee.lifecycleStatus!=='PENDING_ACTIVATION'||employee.accountLocked)return;
    this.busy.set(true);this.error.set('');
    let failed=false;this.api.resendActivation(employee.id).pipe(finalize(()=>this.busy.set(false)),catchError(error=>{failed=true;this.error.set(this.messageOf(error));return of(undefined)}))
      .subscribe(()=>{if(failed){this.invitationOutcomeUnknown.set(true);this.notice.set('The request outcome is unknown. Refresh the employee account before deciding whether to submit another request.');this.refreshCreated();return;}this.showInvitationReview.set(false);this.invitationOutcomeUnknown.set(false);this.invitationRequested.set(true);restoreEmployeeFocus(this.trigger);this.trigger=null;this.notice.set('Activation request accepted. Email delivery is not confirmed. The employee must set their own password through the secure activation flow.');this.refreshCreated();});
  }
  openInvitationReview():void{this.trigger=document.activeElement instanceof HTMLElement?document.activeElement:null;this.showInvitationReview.set(true);this.error.set('');focusEmployeeDialog();}
  closeInvitationReview():void{if(!this.busy()){this.showInvitationReview.set(false);restoreEmployeeFocus(this.trigger);this.trigger=null;}}

  openCreated():void { const employee=this.created(); if(employee)void this.router.navigate(['/employees',employee.id]); }

  private applyInitialAssignments(employee:EmployeeRecord):void {
    const warehouseIds=this.selectedWarehouses(); const roleAssignments=this.assignments();
    const operations=[...warehouseIds.map(warehouseId=>()=>this.api.grantWarehouse(employee.id,warehouseId)),
      ...roleAssignments.map(a=>()=>this.api.grantRole(employee.id,a.role,a.warehouseId)),
      ...(this.makeSuperAdmin()?[()=>this.api.grantRole(employee.id,'SUPER_ADMIN',null)]:[])];
    if(!operations.length){this.busy.set(false);this.notice.set('Employee created in pending activation. Send the activation request when you are ready.');return;}
    let completed=0;let failed:unknown=null;
    from(operations).pipe(concatMap(operation=>operation().pipe(concatMap(value=>{completed++;return of(value)}))),toArray(),catchError(error=>{failed=error;return of([])}),finalize(()=>this.busy.set(false)))
      .subscribe(()=>{
        this.refreshCreated();
        if(failed){this.error.set(`The employee account was created. ${completed} initial assignment operation(s) completed; a later operation failed: ${this.messageOf(failed)}. Review current access before continuing.`);this.notice.set('Account created; access changes may be partial.');}
        else this.notice.set('Employee created and initial assignment requests completed. Review access history before proceeding.');
      });
  }
  private refreshCreated():void { const item=this.created();if(item)this.api.get(item.id).pipe(catchError(()=>of(null))).subscribe(value=>{if(value)this.created.set(value);}); }
  private messageOf(error:unknown):string { const e=error as {status?:number;error?:{detail?:string}}; if(e.status===401)return 'Your session has expired. Sign in again.';if(e.status===403)return 'You are no longer authorized to manage employees.';if(e.status===409)return e.error?.detail??'The employee code, email, or account state conflicts with this request.';if(e.status===400)return e.error?.detail??'The request was rejected. Check the fields and assignments.';return 'The request could not be confirmed. Check the employee directory before retrying.'; }
  @HostListener('document:keydown',['$event']) handleDialogKey(event:KeyboardEvent):void{if(this.showReview()||this.showInvitationReview())trapEmployeeDialogTab(event);}
  @HostListener('document:keydown.escape') escape():void{if(this.showInvitationReview())this.closeInvitationReview();else if(this.showReview())this.cancelReview();}
}
