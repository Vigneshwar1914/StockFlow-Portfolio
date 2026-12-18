import { MoneyAmountComponent } from '../../shared/money-amount.component';
import { formatMoney, formatQuantity } from '../../shared/display-format';
import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { ActionDialogs } from '../../shared/action-dialog';
import { CommonModule } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { FormArray, FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';
import { authorizedWarehouseIds, canReadInventoryCosts, canReadSuppliers, isGlobalSuperAdmin } from '../../core/auth/auth.models';
import { SupplierApiService } from '../suppliers/supplier-api.service';
import { SupplierOffer } from '../suppliers/supplier.models';
import { WarehouseApiService, Warehouse } from '../warehouses/warehouse-api.service';
import { ProcurementApiService, PurchaseOrder, GoodsReceipt, PurchaseOrderLine, CreateReceiptBody } from './procurement-api.service';
import { receiptQuantitiesValid } from './receipt-quantity';
import { humanizeStatus } from '../../shared/humanize-status';
import { EMPTY, forkJoin } from 'rxjs';
import { expand, map, reduce } from 'rxjs/operators';

@Component({
  selector: 'app-procurement-page', standalone: true, imports: [MoneyAmountComponent, ContextBackButtonComponent, CommonModule, ReactiveFormsModule, RouterLink],
  templateUrl: './procurement-page.component.html', styleUrl: './procurement-page.component.scss',
})
export class ProcurementPageComponent {
  readonly formatMoney = formatMoney;
  readonly formatQuantity = formatQuantity;
  private readonly dialogs = inject(ActionDialogs);
  private readonly api = inject(ProcurementApiService);
  private readonly suppliers = inject(SupplierApiService);
  private readonly warehousesApi = inject(WarehouseApiService);
  private readonly auth = inject(AuthService);
  private readonly fb = inject(FormBuilder);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  readonly path = inject(ActivatedRoute).snapshot.routeConfig?.path ?? '';
  readonly section = this.path.startsWith('goods-receipts') ? 'receipts' : 'orders';
  readonly id = this.route.snapshot.paramMap.get('id');
  readonly mode = this.path.endsWith('new') ? 'create' : this.id ? 'detail' : 'list';
  readonly costs = computed(() => canReadInventoryCosts(this.auth.currentEmployee()));
  readonly canFilterSuppliers = computed(() => canReadSuppliers(this.auth.currentEmployee()));
  readonly loading = signal(false); readonly saving = signal(false); readonly error = signal(''); readonly notice = signal('');
  readonly warehouseLookupLoading = signal(false); readonly warehouseLookupError = signal('');
  private readonly completed = signal(false);
  readonly order = signal<PurchaseOrder | null>(null); readonly receipt = signal<GoodsReceipt | null>(null);
  readonly receiptOrder = signal<PurchaseOrder | null>(null);
  readonly receiptCandidates = signal<PurchaseOrder[]>([]);
  readonly orders = signal<PurchaseOrder[]>([]); readonly receipts = signal<GoodsReceipt[]>([]);
  readonly totalElements = signal(0); readonly page = signal(0); readonly status = signal(''); readonly search = signal(''); readonly warehouseFilter = signal(''); readonly supplierFilter = signal('');
  readonly suppliersList = signal<{id:string; label:string}[]>([]); readonly supplierSearch = signal(''); readonly supplierLoading = signal(false); readonly supplierSearchError = signal(''); readonly supplierPage = signal(0); readonly supplierTotal = signal(0); readonly supplierLoadedCount = signal(0); readonly warehouses = signal<Warehouse[]>([]); readonly offers = signal<SupplierOffer[]>([]);
  readonly pageSize = 25;
  private readonly orderIdempotencyKey = crypto.randomUUID();
  private readonly receiptIdempotencyKey = crypto.randomUUID();
  private supplierSearchTimer:ReturnType<typeof setTimeout>|undefined; private supplierSearchVersion=0;
  readonly orderForm = this.fb.group({supplierId:['',Validators.required],warehouseId:['',Validators.required],expectedDeliveryDate:['',Validators.required],reason:['',Validators.required],lines:this.fb.array([this.orderLine()])});
  readonly receiptForm = this.fb.group({reason:['',Validators.required],lines:this.fb.array([])});
  readonly reasonForm = this.fb.group({reason:['',Validators.required]});
  readonly orderLines = this.orderForm.controls.lines as FormArray;
  readonly receiptLines = this.receiptForm.controls.lines as FormArray;
  readonly currentUserId = computed(() => this.auth.currentEmployee()?.id ?? '');
  readonly canManageOrders = computed(() => this.auth.currentEmployee()?.globalCapabilities?.includes('PURCHASE_COST_MANAGE') ?? false);
  readonly canReceive = computed(() => this.auth.currentEmployee()?.roles.some(s => ['SUPER_ADMIN','INVENTORY_MANAGER','PROCUREMENT_MANAGER','WAREHOUSE_STAFF'].includes(s.role)) ?? false);
  readonly canReview = computed(() => isGlobalSuperAdmin(this.auth.currentEmployee()));

  constructor() {
    if (this.mode === 'list') { const params=this.route.snapshot.queryParamMap;const page=Number(params.get('page'));if(Number.isInteger(page)&&page>=0)this.page.set(page);this.search.set(params.get('search')??'');const requestedWarehouse=params.get('warehouseId');const scoped=authorizedWarehouseIds(this.auth.currentEmployee());if(requestedWarehouse)this.warehouseFilter.set(requestedWarehouse);else if(scoped.length>0)this.warehouseFilter.set(scoped[0]);this.loadFilters();this.loadList(); }
    if (this.mode === 'detail' && this.section === 'orders' && this.id) this.loadOrder(this.id);
    if (this.mode === 'detail' && this.section === 'receipts' && this.id) this.loadReceipt(this.id);
    if (this.mode === 'create' && this.section === 'orders') this.loadCreateLookups();
    if (this.mode === 'create' && this.section === 'receipts') this.loadReceiptOrder(this.route.snapshot.queryParamMap.get('purchaseOrderId') ?? '');
  }

  private orderLine() { return this.fb.group({supplierOfferId:['',Validators.required],quantity:['1', [Validators.required, Validators.pattern(/^\d+(\.\d{1,6})?$/)]], discountPercent:['0',[Validators.required,Validators.pattern(/^(100(\.0{1,4})?|\d{1,2}(\.\d{1,4})?)$/)]]}); }
  private receiptLine(line: PurchaseOrderLine) { return this.fb.group({ purchaseOrderLineId:[line.id], deliveredQuantity:['0',[Validators.required,Validators.pattern(/^\d+(\.\d{1,6})?$/)]], acceptedQuantity:['0',[Validators.required,Validators.pattern(/^\d+(\.\d{1,6})?$/)]], damagedQuantity:['0',[Validators.required,Validators.pattern(/^\d+(\.\d{1,6})?$/)]], rejectedQuantity:['0',[Validators.required,Validators.pattern(/^\d+(\.\d{1,6})?$/)]], outstandingQuantity:[line.outstandingQuantity] }); }
  private loadCreateLookups(): void {
    this.loading.set(true);
    this.warehousesApi.listAll({lifecycleStatus:'ACTIVE'}).subscribe({next:rows=>{this.warehouses.set(rows.filter(w=>w.allowNewProcurement));this.loading.set(false);},error:e=>this.fail(e,'Warehouse choices could not be loaded.')});
    this.loadSupplierOptions();
  }
  searchSuppliers(value:string):void {this.supplierSearch.set(value);if(this.supplierSearchTimer)clearTimeout(this.supplierSearchTimer);this.supplierSearchVersion++;this.supplierLoading.set(true);this.supplierPage.set(0);this.supplierTotal.set(0);this.supplierLoadedCount.set(0);this.supplierSearchTimer=setTimeout(()=>this.loadSupplierOptions(),250);}
  loadSupplierOptions(page=0,append=false):void {const version=++this.supplierSearchVersion;this.supplierLoading.set(true);this.supplierSearchError.set('');this.suppliers.list({search:this.supplierSearch().trim()||undefined,lifecycleStatus:'ACTIVE',page,size:25}).subscribe({next:result=>{if(version!==this.supplierSearchVersion)return;const selected=this.suppliersList().find(supplier=>supplier.id===this.orderForm.controls.supplierId.value);const options=append?[...this.suppliersList(),...result.content.map(s=>({id:s.id,label:s.tradingName||s.legalName||s.supplierCode}))]:result.content.map(s=>({id:s.id,label:s.tradingName||s.legalName||s.supplierCode}));if(selected&&!options.some(supplier=>supplier.id===selected.id))options.push(selected);this.suppliersList.set([...new Map(options.map(supplier=>[supplier.id,supplier])).values()]);this.supplierPage.set(page);this.supplierTotal.set(result.totalElements);this.supplierLoadedCount.set(append?this.supplierLoadedCount()+result.content.length:result.content.length);this.supplierLoading.set(false);},error:()=>{if(version!==this.supplierSearchVersion)return;this.supplierLoading.set(false);this.supplierSearchError.set('Supplier choices could not be loaded. Retry the search.');}});}
  loadFilters():void { this.warehouseLookupLoading.set(true);this.warehouseLookupError.set('');this.warehousesApi.listAll().subscribe({next:rows=>{const employee=this.auth.currentEmployee();const ids=authorizedWarehouseIds(employee);this.warehouses.set(isGlobalSuperAdmin(employee)?rows:rows.filter(row=>ids.includes(row.id)));this.warehouseLookupLoading.set(false);},error:()=>{this.warehouseLookupError.set('Authorized warehouse choices could not be loaded. Check the connection and retry.');this.warehouseLookupLoading.set(false);}});if(this.section==='orders'&&this.canFilterSuppliers())this.suppliers.list({page:0,size:100}).subscribe({next:r=>this.suppliersList.set(r.content.map(s=>({id:s.id,label:s.tradingName||s.legalName||s.supplierCode}))),error:()=>undefined}); }
  supplierChanged(id: string): void { this.orderForm.controls.lines.clear(); this.orderForm.controls.lines.push(this.orderLine()); this.offers.set([]); if(!id)return; this.suppliers.offers({supplierId:id,status:'ACTIVE'}).subscribe({next:r=>this.offers.set(r.content),error:e=>this.fail(e,'Supplier offers could not be loaded.')}); }
  addOrderLine(): void { this.orderLines.push(this.orderLine()); }
  removeOrderLine(index:number):void { if(this.orderLines.length>1)this.orderLines.removeAt(index); }
  loadList():void {
    this.loading.set(true);this.error.set('');
    if(this.section==='orders') this.api.purchaseOrders({status:this.status()||undefined,warehouseId:this.warehouseFilter()||undefined,supplierId:this.supplierFilter()||undefined,page:this.page(),size:this.pageSize}).subscribe({next:r=>{this.orders.set(r.content);this.totalElements.set(r.totalElements);this.loading.set(false);},error:e=>this.fail(e,'Purchase orders could not be loaded.')});
    else this.api.receipts({warehouseId:this.warehouseFilter()||undefined,page:this.page(),size:this.pageSize}).subscribe({next:r=>{this.receipts.set(r.content);this.totalElements.set(r.totalElements);this.loading.set(false);},error:e=>this.fail(e,'Goods receipts could not be loaded.')});
  }
  pageBy(delta:number):void {this.page.set(Math.max(0,this.page()+delta));this.loadList();}
  get filteredOrders():PurchaseOrder[]{const q=this.search().trim().toLowerCase();return this.orders().filter(o=>!q||`${o.orderNumber} ${o.supplierName} ${o.status}`.toLowerCase().includes(q));}
  get filteredReceipts():GoodsReceipt[]{const q=this.search().trim().toLowerCase();return this.receipts().filter(r=>!q||`${r.receiptNumber} ${r.purchaseOrderId} ${r.status}`.toLowerCase().includes(q));}
  receiptListQuery(){return {page:this.page(),search:this.search(),warehouseId:this.warehouseFilter()||undefined};}
  receiptReturnQuery(){return {returnTo:'/goods-receipts',...this.receiptListQuery()};}
  createOrder():void {
    this.orderForm.markAllAsTouched();if(this.orderForm.invalid||this.saving())return;
    const v=this.orderForm.getRawValue();const lines=v.lines.filter(x=>x.supplierOfferId).map(x=>({supplierOfferId:x.supplierOfferId!,quantity:x.quantity!,discountPercent:x.discountPercent!}));
    if(new Set(lines.map(x=>x.supplierOfferId)).size!==lines.length){this.error.set('Each supplier offer may appear only once.');return;}
    this.saving.set(true);this.error.set('');this.api.createPurchaseOrder({supplierId:v.supplierId!,warehouseId:v.warehouseId!,expectedDeliveryDate:v.expectedDeliveryDate!,idempotencyKey:this.orderIdempotencyKey,reason:v.reason!.trim(),lines}).subscribe({next:o=>{this.saving.set(false);this.completed.set(true);this.notice.set('Purchase order created.');void this.router.navigateByUrl(`/purchase-orders/${o.id}`);},error:e=>this.fail(e,'Purchase order could not be created. If the response was lost, retrying this unchanged form reuses its idempotency key.')});
  }
  loadOrder(id:string):void {this.loading.set(true);this.api.purchaseOrder(id).subscribe({next:o=>{this.order.set(o);this.loadWarehouseById(o.warehouseId);this.loading.set(false);},error:e=>this.fail(e,'Purchase order could not be loaded.')});}
  loadReceipt(id:string):void {this.loading.set(true);this.api.receipt(id).subscribe({next:r=>{this.receipt.set(r);this.api.purchaseOrder(r.purchaseOrderId).subscribe({next:o=>{this.receiptOrder.set(o);this.loadWarehouseById(o.warehouseId);},error:()=>undefined});this.loading.set(false);},error:e=>this.fail(e,'Goods receipt could not be loaded.')});}
  async transition(action:'submit'|'approve'|'reject'|'cancel') {const o=this.order();if(!o||this.saving())return;const label=action[0].toUpperCase()+action.slice(1);const result=await this.dialogs.open({title:label+' purchase order',action:label,fields:[{key:'reason',label:'Reason'}]});const reason=result?.['reason'];if(!reason?.trim())return;this.saving.set(true);const request=action==='submit'?this.api.submit(o.id,o.version,reason.trim()):action==='cancel'?this.api.cancel(o.id,o.version,reason.trim()):this.api.decide(o.id,o.version,action==='approve'?'APPROVED':'REJECTED',reason.trim());request.subscribe({next:updated=>{this.order.set(updated);this.saving.set(false);this.notice.set(`Purchase order ${action} completed.`);},error:e=>{this.fail(e,`Purchase order ${action} failed.`);if(e?.status===409)this.loadOrder(o.id);}});}
  loadReceiptOrder(id:string):void {if(!id){this.order.set(null);this.receiptLines.clear();this.loadEligibleReceiptOrders();return;}this.receiptCandidates.set([]);this.loading.set(true);this.error.set('');this.api.purchaseOrder(id).subscribe({next:o=>{const lines=o.lines.filter(l=>this.positive(l.outstandingQuantity));if(!['APPROVED','PARTIALLY_RECEIVED'].includes(o.status)||!lines.length){this.order.set(null);this.error.set('This purchase order has no outstanding quantities eligible for receiving.');this.loading.set(false);this.loadEligibleReceiptOrders();return;}this.order.set(o);this.loadWarehouseById(o.warehouseId);this.receiptLines.clear();lines.forEach(l=>this.receiptLines.push(this.receiptLine(l)));this.loading.set(false);},error:e=>this.fail(e,'Eligible purchase order could not be loaded.')});}
  private loadEligibleReceiptOrders():void {
    this.loading.set(true);this.error.set('');
    const statuses=['APPROVED','PARTIALLY_RECEIVED'];
    forkJoin(statuses.map(status=>this.purchaseOrderPages(status))).subscribe({
      next:pages=>{this.receiptCandidates.set(pages.flat().filter(order=>['APPROVED','PARTIALLY_RECEIVED'].includes(order.status)&&order.lines.some(line=>this.positive(line.outstandingQuantity))));this.loading.set(false);},
      error:error=>this.fail(error,'Eligible purchase orders could not be loaded.'),
    });
  }
  private purchaseOrderPages(status:string){
    const size=100;
    return this.api.purchaseOrders({status,page:0,size}).pipe(
      expand(result=>result.page+1<result.totalPages?this.api.purchaseOrders({status,page:result.page+1,size}):EMPTY),
      map(result=>result.content),
      reduce((all,rows)=>all.concat(rows),[] as PurchaseOrder[]),
    );
  }
  get filteredReceiptCandidates():PurchaseOrder[]{const query=this.search().trim().toLocaleLowerCase();return this.receiptCandidates().filter(order=>!query||`${order.orderNumber} ${order.supplierName} ${order.status}`.toLocaleLowerCase().includes(query));}
  positive(v:string):boolean{return decimalUnits(v)>0n;}
  validReceiptLine(index:number):boolean {const x=this.receiptLines.at(index).getRawValue();return receiptQuantitiesValid({delivered:String(x['deliveredQuantity']),accepted:String(x['acceptedQuantity']),damaged:String(x['damagedQuantity']),rejected:String(x['rejectedQuantity']),outstanding:String(x['outstandingQuantity'])});}
  createReceipt():void {const o=this.order();this.receiptForm.markAllAsTouched();if(!o||this.receiptLines.length===0||this.receiptForm.controls.reason.invalid||this.saving())return;if(this.receiptLines.controls.some((_,i)=>!this.validReceiptLine(i))){this.error.set('For each line, delivered must equal accepted, damaged and rejected combined; accepted plus damaged cannot exceed outstanding.');return;}const values=this.receiptForm.getRawValue() as {reason:string;lines:{purchaseOrderLineId:string;deliveredQuantity:string;acceptedQuantity:string;damagedQuantity:string;rejectedQuantity:string}[]};const body:CreateReceiptBody={purchaseOrderId:o.id,expectedOrderVersion:o.version,idempotencyKey:this.receiptIdempotencyKey,reason:values.reason.trim(),lines:values.lines.map(l=>({purchaseOrderLineId:l.purchaseOrderLineId,deliveredQuantity:l.deliveredQuantity,acceptedQuantity:l.acceptedQuantity,damagedQuantity:l.damagedQuantity,rejectedQuantity:l.rejectedQuantity}))};this.saving.set(true);this.error.set('');this.api.createReceipt(body).subscribe({next:r=>{this.saving.set(false);this.completed.set(true);void this.router.navigateByUrl(`/goods-receipts/${r.id}`);},error:e=>{this.fail(e,'Receipt was not confirmed. Reload the order before attempting it again; this form retains its idempotency key.');if(e?.status===0)this.loadReceiptOrder(o.id);}});}
  private fail(e: {error?:{detail?:string;message?:string}},fallback:string):void {this.error.set(e?.error?.detail??e?.error?.message??fallback);this.loading.set(false);this.saving.set(false);}
  warehouseLabel(id:string):string {const warehouse=this.warehouses().find(item=>item.id===id);return warehouse?`${warehouse.warehouseCode} · ${warehouse.name}`:'Warehouse details unavailable';}
  statusLabel(value:string):string {return humanizeStatus(value);}
  recordReference(id:string):string {return `Record ${id.slice(0,8)}`;}
  private loadWarehouseById(id:string):void {if(this.warehouses().some(warehouse=>warehouse.id===id))return;this.warehousesApi.get(id).subscribe({next:warehouse=>this.warehouses.update(rows=>[...rows,warehouse]),error:()=>undefined});}
  isCreator():boolean{return this.order()?.createdBy===this.currentUserId();}
  canDeactivate(): boolean | Promise<boolean> { const dirty=this.mode==='create'&&(this.section==='orders'?this.orderForm.dirty:this.receiptForm.dirty);return this.completed()||!dirty||this.dialogs.discard('Discard your unsaved changes?'); }
  isScopedReceiver(warehouseId:string):boolean {const employee=this.auth.currentEmployee();if(isGlobalSuperAdmin(employee))return true;return employee?.roles.some(s=>s.warehouseId===warehouseId&&['INVENTORY_MANAGER','PROCUREMENT_MANAGER','WAREHOUSE_STAFF'].includes(s.role))??false;}
}

function decimalUnits(value:unknown):bigint {const text=String(value??'0');if(!/^\d+(\.\d{1,6})?$/.test(text))return -1n;const [whole,fraction='']=text.split('.');return BigInt(whole)*1_000_000n+BigInt((fraction+'000000').slice(0,6));}
