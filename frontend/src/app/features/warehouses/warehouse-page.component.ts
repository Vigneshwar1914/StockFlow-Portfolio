import { humanizeStatus } from '../../shared/humanize-status';
import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { ActionDialogs } from '../../shared/action-dialog';
import { Component, HostListener, computed, inject, signal } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { catchError, finalize, of, switchMap } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { isGlobalSuperAdmin } from '../../core/auth/auth.models';
import { Warehouse, WarehouseApiService, WarehousePage, WarehouseWrite } from './warehouse-api.service';

@Component({ selector:'app-warehouse-page', standalone:true, imports:[ContextBackButtonComponent,FormsModule,RouterLink], templateUrl:'./warehouse-page.component.html', styleUrl:'./warehouse-page.component.scss' })
export class WarehousePageComponent {
  private readonly dialogs = inject(ActionDialogs);
  private readonly router=inject(Router); private readonly api=inject(WarehouseApiService); private readonly route=inject(ActivatedRoute); readonly auth=inject(AuthService);
  readonly admin=computed(()=>isGlobalSuperAdmin(this.auth.currentEmployee()));
  readonly page=signal<WarehousePage|null>(null); readonly item=signal<Warehouse|null>(null); readonly loading=signal(false); readonly saving=signal(false); readonly error=signal(''); readonly message=signal(''); readonly blockers=signal<string[]>([]); readonly deferredDependencies=signal<string[]>([]); readonly closureChecked=signal(false); readonly closeDialog=signal(false); readonly closeReason=signal(''); readonly closePassword=signal('');
  readonly query=signal(''); readonly status=signal(''); readonly type=signal(''); readonly current=signal(0); readonly form=signal<WarehouseWrite>(this.blank()); readonly reason=signal(''); readonly addressChangeType=signal('');
  readonly id=this.route.snapshot.paramMap.get('id'); readonly mode=this.route.snapshot.routeConfig?.path?.includes('new')?'new':this.route.snapshot.routeConfig?.path?.includes('edit')?'edit':this.id?'detail':'list';
  joinLocation(...values:(string|null|undefined)[]):string{return values.filter((value):value is string=>!!value).join(', ');}
  readonly statusLabel = humanizeStatus;
  readonly types=['DISTRIBUTION_CENTER','FULFILMENT_CENTER','CROSS_DOCK','COLD_STORAGE','BULK_STORAGE','RETAIL_BACKROOM','OTHER'];
  constructor(){ if(this.id) this.loadItem(); else if(this.mode==='list') this.load(); }
  private blank():WarehouseWrite{return {name:'',type:'DISTRIBUTION_CENTER',description:null,addressLine1:null,addressLine2:null,city:null,state:null,postalCode:null,timeZone:'Asia/Kolkata',contactName:null,contactEmail:null,contactPhone:null,operatingHours:null};}
  load():void{this.loading.set(true);this.error.set('');this.api.list({query:this.query(),lifecycleStatus:this.status(),type:this.type(),page:this.current(),size:25}).pipe(finalize(()=>this.loading.set(false)),catchError(e=>{this.error.set(this.messageOf(e));return of(null)})).subscribe(p=>this.page.set(p));}
  loadItem():void{this.loading.set(true);this.error.set('');this.api.get(this.id!).pipe(finalize(()=>this.loading.set(false)),catchError(e=>{this.error.set(this.messageOf(e));return of(null)})).subscribe(v=>{if(v){this.item.set(v);this.form.set(this.toWrite(v));}});}
  private toWrite(v:Warehouse):WarehouseWrite{return {name:v.name,type:v.type,description:v.description,addressLine1:v.addressLine1,addressLine2:v.addressLine2,city:v.city,state:v.state,postalCode:v.postalCode,timeZone:v.timeZone,contactName:v.contactName,contactEmail:v.contactEmail,contactPhone:v.contactPhone,operatingHours:v.operatingHours};}
  set<K extends keyof WarehouseWrite>(key:K,value:WarehouseWrite[K]):void{this.form.update(v=>({...v,[key]:value}));}
  save():void{if(this.saving())return;const value=this.form();if(!value.name.trim()||!value.type||!value.timeZone?.trim()){this.error.set('Enter a warehouse name, type and time zone.');return;}let operatingHours:unknown=null;if(value.operatingHours?.trim()){try{operatingHours=JSON.parse(value.operatingHours);}catch{this.error.set('Operating hours must be valid JSON.');return;}}const payload={...value,operatingHours} as WarehouseWrite;this.saving.set(true);this.error.set('');const request=this.mode==='new'?this.api.create(payload):this.api.update(this.id!,{...payload,expectedVersion:this.item()!.version,reason:this.reason().trim(),addressChangeType:this.addressChangeType()||undefined} as WarehouseWrite & {expectedVersion:number;reason:string});request.pipe(finalize(()=>this.saving.set(false)),catchError(e=>{this.error.set(this.messageOf(e));return of(null)})).subscribe(result=>{if(result){this.item.set(result);this.form.set(this.toWrite(result));this.message.set(this.mode==='new'?'Warehouse created in Draft.':'Warehouse changes saved.');if(this.mode==='new')void this.router.navigate(['/warehouses',result.id]);}});}
  async lifecycle(action:'activate'|'resume'|'suspend'|'begin-closure'|'cancel-closure'){
    const w=this.item();
    if(!w || this.saving())return;
    const label=action[0].toUpperCase()+action.slice(1).replaceAll('-',' ');
    const categories=['ADMINISTRATIVE','TEMPORARY_OPERATIONAL','SAFETY'] as const;
    const fields: import('../../shared/action-dialog').ActionField[]=[];
    if(action==='suspend')fields.push({key:'category',label:'Suspension category',type:'select',options:categories});
    if(['suspend','begin-closure','cancel-closure'].includes(action))fields.push({key:'reason',label:'Reason'});
    const result=await this.dialogs.open({title:label+' '+w.name,action:label,fields});
    if(!result)return;
    const reason=result['reason']?.trim()??'';
    const category=result['category'] as typeof categories[number];
    this.saving.set(true);const call=action==='activate'?this.api.activate(w.id,w.version):action==='resume'?this.api.resume(w.id,w.version):action==='suspend'?this.api.suspend(w.id,w.version,category,reason):action==='begin-closure'?this.api.beginClosure(w.id,w.version,reason):this.api.cancelClosure(w.id,w.version,reason);call.pipe(finalize(()=>this.saving.set(false)),catchError(e=>{this.error.set(this.messageOf(e));return of(null)})).subscribe(v=>{if(v){this.item.set(v);this.message.set('Warehouse status updated.');}});}
  checkClosure(openFinalDialog=false):void{if(!this.id)return;this.api.closeEligibility(this.id).pipe(catchError(e=>{this.error.set(this.messageOf(e));return of(null)})).subscribe(v=>{if(v){this.blockers.set(v.blockers);this.deferredDependencies.set(v.deferredDependencies);this.closureChecked.set(true);if(openFinalDialog&&!v.blockers.length){this.closeReason.set('');this.closeDialog.set(true);}}});}
  requestFinalClose():void{this.checkClosure(true);}
  submitFinalClose():void{const w=this.item();const reason=this.closeReason().trim();const password=this.closePassword();if(!w||this.blockers().length||!reason||!password)return;this.saving.set(true);this.error.set('');this.api.reauthenticate(password).pipe(switchMap(()=>this.api.close(w.id,w.version,reason)),finalize(()=>this.saving.set(false)),catchError(e=>{this.error.set(this.messageOf(e));return of(null)})).subscribe(closed=>{this.closePassword.set('');if(closed){this.item.set(closed);this.message.set('Warehouse closed.');this.closeDialog.set(false);}});}
  cancelFinalClose():void{this.closePassword.set('');this.closeReason.set('');this.closeDialog.set(false);}
  @HostListener('document:keydown.escape') closeOnEscape():void{if(this.closeDialog())this.cancelFinalClose();}
  previous():void{if(this.current()>0){this.current.update(n=>n-1);this.load();}} next():void{if((this.current()+1)*25<(this.page()?.totalElements??0)){this.current.update(n=>n+1);this.load();}}
  get dirty():boolean{return this.mode==='new'?!this.item()&&Object.entries(this.form()).some(([k,v])=>v!==this.blank()[k as keyof WarehouseWrite]):!!this.item()&&JSON.stringify(this.form())!==JSON.stringify(this.toWrite(this.item()!));}
  canDeactivate(): boolean | Promise<boolean>{return !this.dirty||this.dialogs.discard('Discard unsaved warehouse changes?');}
  private messageOf(e:unknown):string{const x=e as {error?:{detail?:string;message?:string};message?:string};return x.error?.detail??x.error?.message??x.message??'The request could not be completed. Try again.';}
}
