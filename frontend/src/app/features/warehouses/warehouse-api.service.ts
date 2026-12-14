import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { EMPTY, Observable, expand, reduce, switchMap } from 'rxjs';

export interface Warehouse {
  id: string; warehouseCode: string; name: string; type: string; description: string | null;
  addressLine1: string | null; addressLine2: string | null; city: string | null; state: string | null;
  postalCode: string | null; countryCode: string; timeZone: string; contactName: string | null;
  contactEmail: string | null; contactPhone: string | null; operatingHours: string | null;
  lifecycleStatus: 'DRAFT' | 'ACTIVE' | 'SUSPENDED' | 'CLOSING' | 'CLOSED'; everActivated: boolean;
  safetyRestriction: string | null; allowNewProcurement: boolean; allowNewSalesOrders: boolean;
  allowIncomingTransfers: boolean; allowOutgoingTransfers: boolean; primaryManagerEmployeeId: string | null;
  version: number; advisoryWarnings: string[];
}
export interface WarehousePage { content: Warehouse[]; page: number; size: number; totalElements: number; }
export type WarehouseWrite = Pick<Warehouse, 'name' | 'type' | 'description' | 'addressLine1' | 'addressLine2' | 'city' | 'state' | 'postalCode' | 'timeZone' | 'contactName' | 'contactEmail' | 'contactPhone' | 'operatingHours'>;

@Injectable({ providedIn: 'root' })
export class WarehouseApiService {
  private readonly http = inject(HttpClient);
  private csrf():Observable<{token:string}>{return this.http.get<{token:string}>('/api/auth/csrf',{withCredentials:true});}
  list(query: { query?: string; lifecycleStatus?: string; type?: string; page?: number; size?: number } = {}): Observable<WarehousePage> {
    let params = new HttpParams();
    for (const [key, value] of Object.entries(query)) if (value !== undefined && value !== '') params = params.set(key, String(value));
    return this.http.get<WarehousePage>('/api/warehouses', { params });
  }
  listAll(query: { query?: string; lifecycleStatus?: string; type?: string } = {}, pageSize = 100): Observable<Warehouse[]> {
    const size = Math.min(100, Math.max(1, pageSize));
    const fetchPage = (page: number) => this.list({ ...query, page, size });
    return fetchPage(0).pipe(
      expand((result, index) => index + 1 < Math.ceil(result.totalElements / size) ? fetchPage(index + 1) : EMPTY),
      reduce((all, result) => all.concat(result.content), [] as Warehouse[]),
    );
  }
  get(id: string): Observable<Warehouse> { return this.http.get<Warehouse>(`/api/warehouses/${encodeURIComponent(id)}`); }
  create(value: WarehouseWrite): Observable<Warehouse> { return this.http.post<Warehouse>('/api/warehouses', value); }
  update(id: string, value: WarehouseWrite & { expectedVersion: number; reason: string }): Observable<Warehouse> { return this.http.put<Warehouse>(`/api/warehouses/${encodeURIComponent(id)}`, value); }
  activate(id: string, expectedVersion: number): Observable<Warehouse> { return this.http.post<Warehouse>(`/api/warehouses/${encodeURIComponent(id)}/activate`, { expectedVersion }); }
  resume(id: string, expectedVersion: number): Observable<Warehouse> { return this.http.post<Warehouse>(`/api/warehouses/${encodeURIComponent(id)}/resume`, { expectedVersion }); }
  suspend(id: string, expectedVersion: number, category: 'ADMINISTRATIVE'|'TEMPORARY_OPERATIONAL'|'SAFETY', reason: string): Observable<Warehouse> { return this.http.post<Warehouse>(`/api/warehouses/${encodeURIComponent(id)}/suspend`, { expectedVersion, category, reason }); }
  closeEligibility(id: string): Observable<{ blockers: string[]; deferredDependencies: string[] }> { return this.http.get<{ blockers: string[]; deferredDependencies: string[] }>(`/api/warehouses/${encodeURIComponent(id)}/closure-eligibility`); }
  beginClosure(id:string,expectedVersion:number,reason:string):Observable<Warehouse>{return this.http.post<Warehouse>(`/api/warehouses/${encodeURIComponent(id)}/begin-closure`,{expectedVersion,reason});}
  cancelClosure(id:string,expectedVersion:number,reason:string):Observable<Warehouse>{return this.http.post<Warehouse>(`/api/warehouses/${encodeURIComponent(id)}/cancel-closure`,{expectedVersion,reason});}
  reauthenticate(currentPassword:string):Observable<void>{return this.csrf().pipe(switchMap(({token})=>this.http.post<void>('/api/auth/reauthenticate',{currentPassword},{headers:new HttpHeaders({'X-XSRF-TOKEN':token}),withCredentials:true})));}
  close(id:string,expectedVersion:number,reason:string):Observable<Warehouse>{return this.http.post<Warehouse>(`/api/warehouses/${encodeURIComponent(id)}/close`,{expectedVersion,reason});}
}
