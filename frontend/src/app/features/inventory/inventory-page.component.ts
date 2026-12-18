import { MoneyAmountComponent } from '../../shared/money-amount.component';
import { formatMoney, formatQuantity } from '../../shared/display-format';
import { humanizeStatus } from '../../shared/humanize-status';
import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, finalize, of, Subscription, switchMap } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { canReadInventoryCosts, inventoryWarehouseIds, isGlobalSuperAdmin } from '../../core/auth/auth.models';
import { WarehouseApiService, Warehouse } from '../warehouses/warehouse-api.service';
import { Balance, BalancePage, InventoryApiService, Movement, MovementPage, Product } from './inventory-api.service';

@Component({selector:'app-inventory-page',standalone:true,imports: [MoneyAmountComponent, ContextBackButtonComponent,RouterLink,DatePipe],templateUrl:'./inventory-page.component.html',styleUrl:'./inventory-page.component.scss'})
export class InventoryPageComponent {
 private readonly api=inject(InventoryApiService);private readonly warehousesApi=inject(WarehouseApiService);private readonly route=inject(ActivatedRoute);private readonly auth=inject(AuthService);private readonly destroyRef=inject(DestroyRef);
 readonly movementProduct = signal<Product|null>(null);
 readonly id=this.route.snapshot.paramMap.get('mappingId');readonly mode=this.route.snapshot.routeConfig?.path?.includes('movements')?'movements':this.id?'detail':'list';
 readonly ids=signal<string[]>([]);readonly warehouses=signal<Warehouse[]>([]);readonly warehouseLookupLoading=signal(false);readonly warehouseLookupError=signal('');readonly selected=signal('');readonly page=signal<BalancePage|null>(null);readonly movements=signal<MovementPage|null>(null);readonly balance=signal<Balance|null>(null);readonly products=signal<Record<string,Product>>({});readonly loading=signal(false);readonly error=signal('');readonly current=signal(0);
 readonly global=computed(()=>isGlobalSuperAdmin(this.auth.currentEmployee()));readonly costs=computed(()=>canReadInventoryCosts(this.auth.currentEmployee()));
 private balanceRequestVersion=0;private movementRequestVersion=0;private balanceSubscription?:Subscription;private movementSubscription?:Subscription;
 constructor(){const emp=this.auth.currentEmployee();const ids=inventoryWarehouseIds(emp);this.ids.set(ids);if(isGlobalSuperAdmin(emp)){this.selected.set(this.route.snapshot.queryParamMap.get('warehouseId')??'');this.loadWarehouses();}else{if(ids.length)this.selected.set(this.route.snapshot.queryParamMap.get('warehouseId')&&ids.includes(this.route.snapshot.queryParamMap.get('warehouseId')!)?this.route.snapshot.queryParamMap.get('warehouseId')!:ids[0]);this.loadScopedWarehouses();}
   if(this.mode==='movements'){if(!this.global())this.loadMovements();}else if(this.mode==='detail')this.loadDetail();else if(!this.global())this.loadBalances();}
 private loadWarehouses():void{this.warehousesApi.listAll().pipe(catchError(e=>{this.error.set(this.messageOf(e));return of(null)})).subscribe(result=>{const rows=result??[];this.warehouses.set(rows);if(this.mode==='movements'){const requested=this.route.snapshot.queryParamMap.get('warehouseId');const selected=requested&&rows.some(w=>w.id===requested)?requested:rows[0]?.id??'';this.selected.set(selected);if(selected)this.loadMovementData(selected,this.route.snapshot.queryParamMap.get('mappingId')??undefined);}else if(this.mode==='list'){const requested=this.selected();if(requested&&!rows.some(w=>w.id===requested))this.selected.set('');this.loadBalances();}});}
 loadScopedWarehouses():void{const ids=new Set(this.ids());this.warehouseLookupLoading.set(true);this.warehouseLookupError.set('');this.warehousesApi.listAll().pipe(takeUntilDestroyed(this.destroyRef),catchError(e=>{this.warehouseLookupError.set(this.messageOf(e));return of(null)}),finalize(()=>this.warehouseLookupLoading.set(false))).subscribe(rows=>{if(rows)this.warehouses.set(rows.filter(warehouse=>ids.has(warehouse.id)));});}
 loadBalances(): void {
   this.balanceSubscription?.unsubscribe();
   const request = ++this.balanceRequestVersion;
   const warehouseId = this.selected();
   this.page.set(null);
   this.products.set({});
   this.error.set('');
   if (!this.global() && !this.ids().includes(warehouseId)) {
     this.loading.set(false);
     this.error.set('No authorized warehouse scope is available.');
     return;
   }
   this.loading.set(true);
   this.balanceSubscription = this.api.balances(warehouseId || undefined, this.current()).pipe(
     takeUntilDestroyed(this.destroyRef),
     finalize(() => {
       if (request === this.balanceRequestVersion) this.loading.set(false);
     }),
   ).subscribe({
     next: page => {
       if (request !== this.balanceRequestVersion) return;
       if (warehouseId && page.content.some(row => row.warehouseId !== warehouseId)) {
         this.error.set('Stock records did not match the selected warehouse. Please refresh.');
         return;
       }
       this.storeProducts(page.content);
       this.page.set(page);
     },
     error: e => {
       if (request === this.balanceRequestVersion) this.error.set(this.messageOf(e));
     },
   });
 }
 selectWarehouse(id:string):void{if(this.global()?!!id&&!this.warehouses().some(w=>w.id===id):!this.ids().includes(id))return;this.selected.set(id);this.current.set(0);if(this.mode==='movements'){if(id)this.loadMovementData(id,this.route.snapshot.queryParamMap.get('mappingId')??undefined);}else if(this.mode==='detail'){this.loadDetail();}else this.loadBalances();}
 refresh():void{if(this.loading())return;if(this.mode==='movements')this.loadMovementData(this.selected(),this.route.snapshot.queryParamMap.get('mappingId')??undefined);else if(this.mode==='detail')this.loadDetail();else this.loadBalances();}
 private storeProducts(rows:readonly {productId:string;productName?:string;productSku?:string;baseUnitCode?:string|null}[]):void{const products={...this.products()};for(const row of rows){if(!row.productId||!row.productName)continue;products[row.productId]={id:row.productId,name:row.productName,sku:row.productSku??'',baseUnitCode:row.baseUnitCode??null};}this.products.set(products);}
 private loadDetail():void{if(!this.id)return;this.loading.set(true);this.error.set('');this.api.mapping(this.id).pipe(catchError(e=>{this.error.set(this.messageOf(e));return of(null)})).subscribe(mapping=>{if(!mapping){this.loading.set(false);return;}this.findBalance(mapping.warehouseId,0);});}
 private findBalance(warehouseId:string,page:number):void{this.api.balances(warehouseId,page,100).pipe(catchError(e=>{this.error.set(this.messageOf(e));return of(null)})).subscribe(result=>{if(!result){this.loading.set(false);return;}const item=result.content.find(b=>b.mappingId===this.id);if(item){this.balance.set(item);this.storeProducts([item]);this.loading.set(false);this.loadMovementData(item.warehouseId,item.mappingId);}else if(page+1<result.totalPages){this.findBalance(warehouseId,page+1);}else{this.error.set('No stock balance is available for this product and warehouse.');this.loading.set(false);}});}
 private loadMovements():void{if(this.global())return;const requested=this.route.snapshot.queryParamMap.get('warehouseId');const wh=requested&&this.ids().includes(requested)?requested:this.ids()[0];if(!wh){this.error.set('Choose an authorized warehouse to view its movement ledger.');return;}this.selected.set(wh);this.loadMovementData(wh,this.route.snapshot.queryParamMap.get('mappingId')??undefined);}
 loadMovementData(warehouseId:string,mappingId?:string):void{this.movementSubscription?.unsubscribe();const request=++this.movementRequestVersion;if(this.mode==='movements'){this.products.set({});this.movements.set(null);this.movementProduct.set(null);}this.loading.set(true);this.error.set('');this.movementSubscription=this.api.movements(warehouseId,mappingId,this.current()).pipe(takeUntilDestroyed(this.destroyRef),catchError(e=>{if(request===this.movementRequestVersion)this.error.set(this.messageOf(e));return of(null)}),finalize(()=>{if(request===this.movementRequestVersion)this.loading.set(false)})).subscribe(p=>{if(request!==this.movementRequestVersion)return;this.movements.set(p);if(p){
      this.storeProducts(p.content);
      if(this.mode==='movements' && mappingId){
        const row=p.content[0];
        if(row) this.movementProduct.set(this.products()[row.productId]??null);
        else this.api.mapping(mappingId).pipe(
          switchMap(mapping=>mapping.warehouseId===warehouseId?this.api.product(mapping.productId):of(null)),
          catchError(()=>of(null)), takeUntilDestroyed(this.destroyRef)
        ).subscribe(product=>{if(request===this.movementRequestVersion)this.movementProduct.set(product);});
      }
    }});}
 changePage(delta:number):void{const next=this.current()+delta;if(next<0)return;this.current.set(next);if(this.mode==='movements')this.loadMovementData(this.selected(),this.route.snapshot.queryParamMap.get('mappingId')??undefined);else this.loadBalances();}
 warehouseName(id:string):string{const warehouse=this.warehouses().find(w=>w.id===id);return warehouse?`${warehouse.warehouseCode} · ${warehouse.name}`:'Warehouse details unavailable';}
 productName(id:string):string{const p=this.products()[id];return p?.name?`${p.name}${p.sku?` · ${p.sku}`:''}`:'Product details unavailable';}
 quantityWithUnit(productId:string,value:string):string{const unit=this.products()[productId]?.baseUnitCode;return `${this.quantity(value)} ${unit||'Unit unavailable'}`;}
 readonly statusLabel = humanizeStatus;
 reservedQuantity(balance:Balance):string{return this.subtractQuantity(balance.sellableQuantity,balance.availableQuantity);}
 readonly quantity = formatQuantity;
 movementChanges(row:Movement):string{const unit=this.products()[row.productId]?.baseUnitCode??'Unit unavailable';return [`Sellable ${this.signedQuantity(row.sellableDelta)}`,`Damaged ${this.signedQuantity(row.damagedDelta)}`,`Quarantined ${this.signedQuantity(row.quarantinedDelta)}`].map(value=>`${value} ${unit}`).join(' · ');}
 movementAfter(row:Movement):string{const unit=this.products()[row.productId]?.baseUnitCode??'Unit unavailable';return [`Sellable ${this.quantity(row.sellableAfter)}`,`Damaged ${this.quantity(row.damagedAfter)}`,`Quarantined ${this.quantity(row.quarantinedAfter)}`].map(value=>`${value} ${unit}`).join(' · ');}
 formatInr(value:string|number|null|undefined):string { const money = formatMoney(value); return money === '—' ? 'Cost unavailable' : money; }

 private signedQuantity(value:string):string{return `${String(value).startsWith('-')?'':'+'}${this.quantity(value)}`;}

 private subtractQuantity(left:string,right:string):string{const toScaled=(value:string):bigint=>{const negative=String(value).startsWith('-');const raw=negative?String(value).slice(1):String(value);const [integer,fraction='']=raw.split('.');const scaled=BigInt(integer)*1000000n+BigInt((fraction+'000000').slice(0,6));return negative?-scaled:scaled;};const result=toScaled(left)-toScaled(right);const negative=result<0n;const absolute=negative?-result:result;const integer=(absolute/1000000n).toString();const fraction=(absolute%1000000n).toString().padStart(6,'0');return `${negative?'-':''}${integer}.${fraction}`;}
 private messageOf(e:unknown):string{const x=e as {error?:{detail?:string;message?:string};status?:number;statusText?:string};return x.error?.detail??x.error?.message??('Inventory could not be loaded'+(x.status?' ('+x.status+' '+(x.statusText??'')+')':'')+'. Check the connection and try again.');}
}
