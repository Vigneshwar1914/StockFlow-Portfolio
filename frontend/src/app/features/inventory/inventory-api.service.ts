import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, map } from 'rxjs';
export interface Balance { mappingId:string; productId:string; warehouseId:string; mappingStatus:string; productName?:string; productSku?:string; baseUnitCode?:string|null; sellableQuantity:string; damagedQuantity:string; quarantinedQuantity:string; physicalQuantity:string; availableQuantity:string; availabilityBasis:string; valuationStatus:string; carryingValue?:string|null; balanceVersion:number; }
export interface BalancePage { content:Balance[]; page:number; size:number; totalElements:number; totalPages:number; }
export interface Movement { id:string; mappingId:string; productId:string; warehouseId:string; productName?:string; productSku?:string; baseUnitCode?:string|null; sequenceNumber:number; movementType:string; occurredAt:string; sellableDelta:string; damagedDelta:string; quarantinedDelta:string; sellableAfter:string; damagedAfter:string; quarantinedAfter:string; valuationStatus:string; carryingValueDelta?:string|null; reason:string; }
export interface MovementPage { content:Movement[]; page:number; size:number; totalElements:number; totalPages:number; }
export interface Product { id:string; sku:string; name:string; baseUnitCode:string|null; }
export interface ProductWarehouseMapping { id:string; productId:string; warehouseId:string; lifecycleStatus:string; }
export interface MappingPage { content:ProductWarehouseMapping[]; page:number; size:number; totalElements:number; }
@Injectable({providedIn:'root'})
export class InventoryApiService {
  private readonly http=inject(HttpClient);
  balances(warehouseId:string|undefined,page=0,size=25):Observable<BalancePage>{let params=new HttpParams().set('page',page).set('size',size);if(warehouseId)params=params.set('warehouseId',warehouseId);return this.getLossless<BalancePage>('/api/inventory/balances',params);}
  movements(warehouseId:string,mappingId?:string,page=0,size=25):Observable<MovementPage>{let params=new HttpParams().set('warehouseId',warehouseId).set('page',page).set('size',size);if(mappingId)params=params.set('mappingId',mappingId);return this.getLossless<MovementPage>('/api/inventory/movements',params);}
  product(id:string):Observable<Product>{return this.http.get<Product>(`/api/products/${encodeURIComponent(id)}`);}
  mapping(id:string):Observable<ProductWarehouseMapping>{return this.http.get<ProductWarehouseMapping>(`/api/product-warehouse-mappings/${encodeURIComponent(id)}`);}
  mappings(query:{warehouseId?:string;productId?:string;lifecycleStatus?:string;search?:string;page?:number;size?:number}={}):Observable<MappingPage>{let params=new HttpParams();for(const[key,value]of Object.entries(query))if(value!==undefined&&value!=='')params=params.set(key,String(value));return this.http.get<MappingPage>('/api/product-warehouse-mappings',{params});}
  private getLossless<T>(url:string,params:HttpParams):Observable<T>{return this.http.get(url,{params,responseType:'text'}).pipe(map(body=>JSON.parse(body.replace(/("(?:sellableQuantity|damagedQuantity|quarantinedQuantity|physicalQuantity|availableQuantity|sellableDelta|damagedDelta|quarantinedDelta|sellableAfter|damagedAfter|quarantinedAfter|carryingValue|carryingValueDelta)"\s*:\s*)(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)/g,'$1"$2"')) as T));}
}
