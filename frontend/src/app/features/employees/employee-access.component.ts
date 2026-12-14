import { humanizeStatus } from '../../shared/humanize-status';
import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { ActionDialogs } from '../../shared/action-dialog';
import { Component, HostListener, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { ActivatedRoute } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';
import { catchError, concatMap, finalize, from, Observable, of, switchMap, tap, toArray } from 'rxjs';
import { EmployeeApiService, AssignmentHistoryEntry, EmployeeRecord, EmployeeRole, GlobalGrant } from './employee-api.service';
import { WarehouseApiService } from '../warehouses/warehouse-api.service';
import { focusEmployeeDialog, restoreEmployeeFocus, trapEmployeeDialogTab } from './employee-dialog-focus';

type AccessOperation=
  | {id:string;kind:'add-warehouse';warehouseId:string}
  | {id:string;kind:'revoke-warehouse';entry:AssignmentHistoryEntry}
  | {id:string;kind:'add-role';role:EmployeeRole;warehouseId:string|null}
  | {id:string;kind:'revoke-role';entry:AssignmentHistoryEntry}
  | {id:string;kind:'add-global';role:Exclude<EmployeeRole,'SUPER_ADMIN'|'WAREHOUSE_STAFF'>}
  | {id:string;kind:'revoke-global';grant:GlobalGrant};
const ROLE_OPTIONS:EmployeeRole[]=['SUPER_ADMIN','INVENTORY_MANAGER','PROCUREMENT_MANAGER','WAREHOUSE_STAFF','SALES_MANAGER','AUDITOR'];
const GLOBAL_OPTIONS:Exclude<EmployeeRole,'SUPER_ADMIN'|'WAREHOUSE_STAFF'>[]=['INVENTORY_MANAGER','PROCUREMENT_MANAGER','SALES_MANAGER','AUDITOR'];
const uid=():string=>globalThis.crypto?.randomUUID?.()??`${Date.now()}-${Math.random()}`;

@Component({selector:'app-employee-access',imports:[ContextBackButtonComponent,DatePipe],templateUrl:'./employee-access.component.html',styleUrl:'./employee-access.component.scss'})
export class EmployeeAccessComponent {
  readonly humanizeStatus = humanizeStatus;
  private readonly dialogs = inject(ActionDialogs);
  private readonly api=inject(EmployeeApiService);private readonly route=inject(ActivatedRoute);private readonly warehousesApi=inject(WarehouseApiService);private readonly auth=inject(AuthService);
  readonly id=this.route.snapshot.paramMap.get('id')??'';readonly employee=signal<EmployeeRecord|null>(null);readonly assignments=signal<AssignmentHistoryEntry[]>([]);readonly grants=signal<GlobalGrant[]>([]);readonly warehouses=signal<{id:string;warehouseCode:string;name:string}[]>([]);
  readonly loading=signal(true);readonly saving=signal(false);readonly error=signal('');readonly notice=signal('');readonly drafts=signal<AccessOperation[]>([]);readonly selectedWarehouse=signal('');readonly selectedRole=signal<EmployeeRole|''>('');readonly selectedRoleWarehouse=signal('');readonly selectedGlobalRole=signal<Exclude<EmployeeRole,'SUPER_ADMIN'|'WAREHOUSE_STAFF'>|''>('');readonly globalReason=signal('');readonly password=signal('');readonly grantsUnlocked=signal(false);readonly grantsLoading=signal(false);readonly showReview=signal(false);readonly showCredential=signal(false);
  readonly roleOptions=ROLE_OPTIONS;readonly globalOptions=GLOBAL_OPTIONS;
  private trigger:HTMLElement|null=null;
  get currentEmployeeId():string{return this.auth.currentEmployee()?.id??'';}
  canDeactivate(): boolean | Promise<boolean>{return !this.saving()&&(this.drafts().length===0||this.dialogs.discard('Discard proposed access changes?'));}
  constructor(){this.load();this.warehousesApi.listAll().pipe(catchError(()=>of(null))).subscribe(rows=>{if(rows)this.warehouses.set(rows.filter(w=>w.lifecycleStatus==='DRAFT'||w.lifecycleStatus==='ACTIVE').map(({id,warehouseCode,name})=>({id,warehouseCode,name})));});}
  load():void{this.loading.set(true);this.error.set('');this.api.get(this.id).pipe(switchMap(employee=>{this.employee.set(employee);return this.api.assignmentHistory(this.id);}),finalize(()=>this.loading.set(false)),catchError(e=>{this.error.set(this.messageOf(e));return of(null)})).subscribe(rows=>{if(rows)this.assignments.set(rows);});}
  currentAssignments():AssignmentHistoryEntry[]{return this.assignments().filter(a=>a.revokedAt===null);}
  activeWarehouses():AssignmentHistoryEntry[]{return this.currentAssignments().filter(a=>!a.role&&!!a.warehouseId);}
  roleWarehouses():{id:string;warehouseCode:string;name:string}[]{const removed=new Set(this.drafts().filter((op):op is Extract<AccessOperation,{kind:'revoke-warehouse'}>=>op.kind==='revoke-warehouse').map(op=>op.entry.warehouseId));const active=new Set(this.activeWarehouses().map(a=>a.warehouseId).filter((id):id is string=>!!id));const added=new Set(this.drafts().filter((op):op is Extract<AccessOperation,{kind:'add-warehouse'}>=>op.kind==='add-warehouse').map(op=>op.warehouseId));return this.warehouses().filter(w=>(active.has(w.id)&&!removed.has(w.id))||added.has(w.id));}
  availableWarehouses():{id:string;warehouseCode:string;name:string}[]{const active=new Set(this.activeWarehouses().map(a=>a.warehouseId));const pending=new Set(this.drafts().filter((x):x is Extract<AccessOperation,{kind:'add-warehouse'}>=>x.kind==='add-warehouse').map(x=>x.warehouseId));return this.warehouses().filter(w=>!active.has(w.id)&&!pending.has(w.id));}
  nameOf(id:string|null):string{if(!id)return 'Organization-wide';const w=this.warehouses().find(item=>item.id===id);return w?`${w.warehouseCode} · ${w.name}`:'Warehouse details unavailable';}
  readonly labelRole = humanizeStatus;
  addWarehouse():void{const id=this.selectedWarehouse();if(!id)return;if(this.activeWarehouses().some(entry=>entry.warehouseId===id)||this.drafts().some(operation=>operation.kind==='add-warehouse'&&operation.warehouseId===id)){this.error.set('This warehouse access is already active or proposed.');return;}this.queue({id:uid(),kind:'add-warehouse',warehouseId:id});this.selectedWarehouse.set('');}
  removeWarehouse(entry:AssignmentHistoryEntry):void{if(!entry.warehouseId||this.drafts().some(op=>op.kind==='revoke-warehouse'&&op.entry.id===entry.id))return;const dependent=this.currentAssignments().filter(a=>a.role&&a.warehouseId===entry.warehouseId);const ids=new Set([entry.id,...dependent.map(a=>a.id)]);this.drafts.update(list=>[...list.filter(op=>!((op.kind==='revoke-role'&&ids.has(op.entry.id))||(op.kind==='add-role'&&op.warehouseId===entry.warehouseId))),{id:uid(),kind:'revoke-warehouse',entry}]);}
  addRole():void{const role=this.selectedRole();if(!role)return;const warehouseId=role==='SUPER_ADMIN'?null:this.selectedRoleWarehouse();if(role!=='SUPER_ADMIN'&&!warehouseId){this.error.set('Choose an assigned warehouse for this role.');return;}if(role!=='SUPER_ADMIN'&&!this.roleWarehouses().some(w=>w.id===warehouseId)){this.error.set('This warehouse scope is being removed or is not assigned.');return;}if(this.roleAlreadyActive(role,warehouseId)){this.error.set('This role is already active in that scope.');return;}if(this.auditConflict(role)){this.error.set('Auditor access must remain exclusive across role and global grant assignments.');return;}this.queue({id:uid(),kind:'add-role',role,warehouseId});this.error.set('');}
  removeRole(entry:AssignmentHistoryEntry):void{if(!entry.role||this.drafts().some(op=>op.kind==='revoke-role'&&op.entry.id===entry.id))return;this.queue({id:uid(),kind:'revoke-role',entry});}
  addGlobal():void{const employee=this.employee();if(!employee||employee.lifecycleStatus!=='ACTIVE'||employee.accountLocked){this.error.set('Global role grants require an active, unlocked employee.');return;}const role=this.selectedGlobalRole();if(!role)return;if(this.grants().some(g=>g.role===role&&g.revokedAt===null)||this.drafts().some(op=>op.kind==='add-global'&&op.role===role)){this.error.set('This global grant is already active or proposed.');return;}if(this.auditConflict(role)){this.error.set('Auditor access must remain exclusive across role and global grant assignments.');return;}this.queue({id:uid(),kind:'add-global',role});}
  removeGlobal(grant:GlobalGrant):void{if(!grant.revokedAt&&!this.drafts().some(op=>op.kind==='revoke-global'&&op.grant.id===grant.id))this.queue({id:uid(),kind:'revoke-global',grant});}
  undo(id:string):void {
    const proposal=this.drafts().find(item=>item.id===id);
    this.drafts.update(items=>items.filter(item=>item.id!==id && !(proposal?.kind==='add-warehouse' && item.kind==='add-role' && item.warehouseId===proposal.warehouseId)));
  }
  openReview():void{if(this.drafts().length){this.trigger=document.activeElement instanceof HTMLElement?document.activeElement:null;this.showReview.set(true);this.error.set('');focusEmployeeDialog();}}
  cancelReview():void{if(!this.saving()){this.showReview.set(false);this.restoreDialogFocus();}}
  reviewText(op:AccessOperation):string{switch(op.kind){case'add-warehouse':return `Add warehouse scope: ${this.nameOf(op.warehouseId)}`;case'revoke-warehouse':return `Remove warehouse scope: ${this.nameOf(op.entry.warehouseId)} and its active warehouse roles`;case'add-role':return `Add ${this.labelRole(op.role)} · ${this.nameOf(op.warehouseId)}`;case'revoke-role':return `Remove ${this.labelRole(op.entry.role!)} · ${this.nameOf(op.entry.warehouseId)}`;case'add-global':return `Grant organization-wide ${this.labelRole(op.role)}`;case'revoke-global':return `Revoke organization-wide ${this.labelRole(op.grant.role)}`;}}
  reviewRequiresReason():boolean{return this.drafts().some(op=>op.kind==='add-global'||op.kind==='revoke-global');}
  confirmChanges():void{const employee=this.employee();const ops=this.orderedOperations();if(!employee||!ops.length||this.saving())return;if(this.reviewRequiresReason()&&(!this.globalReason().trim()||!this.password())){this.error.set('Enter a reason and current password for organization-wide grant changes.');return;}
    this.saving.set(true);this.error.set('');this.notice.set('');let failed:unknown=null;const done=new Set<string>();
    from(ops).pipe(concatMap(op=>this.execute(op).pipe(tap(()=>{done.add(op.id);this.drafts.update(items=>items.filter(item=>item.id!==op.id));}),catchError(error=>{failed=error;return from([{failed:true}]).pipe(concatMap(()=>{throw error;}));}))),toArray(),catchError(()=>of([])),finalize(()=>this.saving.set(false)))
      .subscribe(()=>{this.showReview.set(false);this.showCredential.set(false);this.restoreDialogFocus();this.globalReason.set('');this.notice.set(failed?`${done.size} access operation(s) completed before a later request failed. Remaining proposals are still shown; review authoritative state before retrying.`:'Access requests completed. Confirmed assignments are refreshed from the server.');if(failed)this.error.set(this.messageOf(failed));const password=this.password();this.load();if(this.grantsUnlocked()&&password)this.unlockGrantsAfterAuth(password);else this.password.set('');});
  }
  unlockGlobalHistory():void{if(!this.password()||this.grantsLoading())return;this.grantsLoading.set(true);this.error.set('');this.api.reauthenticate(this.password()).pipe(switchMap(()=>this.api.globalGrants(this.id)),finalize(()=>this.grantsLoading.set(false)),catchError(e=>{this.error.set(this.messageOf(e));return of(null)})).subscribe(rows=>{if(rows){this.grants.set(rows);this.grantsUnlocked.set(true);const modal=this.showCredential();this.showCredential.set(false);this.password.set('');if(modal)this.restoreDialogFocus();this.notice.set('Global grant history loaded after recent authentication.');}});}
  activeGlobalGrants():GlobalGrant[]{return this.grants().filter(g=>!g.revokedAt);}
  openGlobalCredential():void{this.trigger=document.activeElement instanceof HTMLElement?document.activeElement:null;this.showCredential.set(true);this.password.set('');this.error.set('');focusEmployeeDialog();}
  closeGlobalCredential():void{if(!this.grantsLoading()){this.showCredential.set(false);this.password.set('');this.restoreDialogFocus();}}
  private unlockGrantsAfterAuth(password:string):void{this.api.reauthenticate(password).pipe(switchMap(()=>this.api.globalGrants(this.id)),catchError(()=>of(null))).subscribe(rows=>{if(rows)this.grants.set(rows);this.password.set('');});}
  private orderedOperations():AccessOperation[]{const order:Record<AccessOperation['kind'],number>={'revoke-global':0,'revoke-role':1,'add-warehouse':2,'add-role':3,'add-global':4,'revoke-warehouse':5};return [...this.drafts()].sort((a,b)=>order[a.kind]-order[b.kind]);}
  private execute(op:AccessOperation):Observable<unknown>{const id=this.id;switch(op.kind){case'add-warehouse':return this.api.grantWarehouse(id,op.warehouseId);case'revoke-warehouse':return this.api.revokeWarehouse(id,op.entry.id);case'add-role':return this.api.grantRole(id,op.role,op.warehouseId);case'revoke-role':return this.api.revokeRole(id,op.entry.id);case'add-global':return this.api.reauthenticate(this.password()).pipe(switchMap(()=>this.api.grantGlobal(id,op.role,this.globalReason().trim())));case'revoke-global':return this.api.reauthenticate(this.password()).pipe(switchMap(()=>this.api.revokeGlobal(id,op.grant.id,this.globalReason().trim())));}}
  private queue(operation:AccessOperation):void{this.drafts.update(items=>[...items,operation]);this.error.set('');}
  private roleAlreadyActive(role:EmployeeRole,warehouseId:string|null):boolean{return this.currentAssignments().some(a=>a.role===role&&a.warehouseId===warehouseId)||this.drafts().some(a=>a.kind==='add-role'&&a.role===role&&a.warehouseId===warehouseId);}
  private auditConflict(role:EmployeeRole):boolean{const activeRoles=this.currentAssignments().filter(a=>a.role&&!this.drafts().some(op=>(op.kind==='revoke-role'&&op.entry.id===a.id)||(op.kind==='revoke-warehouse'&&op.entry.warehouseId===a.warehouseId))).map(a=>a.role!);const activeGlobal=this.activeGlobalGrants().filter(g=>!this.drafts().some(op=>op.kind==='revoke-global'&&op.grant.id===g.id)).map(g=>g.role);const pending=this.drafts().flatMap(op=>op.kind==='add-role'?[op.role]:op.kind==='add-global'?[op.role]:[]);const all=[...activeRoles,...activeGlobal,...pending];return role==='AUDITOR'?all.some(r=>r!=='AUDITOR'):all.includes('AUDITOR');}
  @HostListener('document:keydown',['$event']) handleDialogKey(event:KeyboardEvent):void{if(this.showReview()||this.showCredential())trapEmployeeDialogTab(event);}
  @HostListener('document:keydown.escape') escape():void{if(this.showCredential())this.closeGlobalCredential();else if(this.showReview())this.cancelReview();}
  private restoreDialogFocus():void{restoreEmployeeFocus(this.trigger);this.trigger=null;}
  private messageOf(error:unknown):string{const e=error as {status?:number;error?:{detail?:string}};if(e.status===401)return 'Your session has expired. Sign in again.';if(e.status===403)return 'Authorization changed or recent authentication is required. Reauthenticate and review access.';if(e.status===404)return 'The employee or assignment no longer exists. Refresh current access.';if(e.status===409)return e.error?.detail??'The account or assignment changed. Review the latest assignments before retrying.';if(e.status===400)return e.error?.detail??'This role and warehouse combination is not allowed. Review the assignment requirements.';return 'The request could not be confirmed. Refresh access before retrying.';}
}
