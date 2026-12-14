import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export interface SalesOrderLine {
  id: string;
  productId: string;
  sku: string;
  productName: string;
  unitCode: string;
  quantity: string | number;
  dispatchedQuantity: string | number;
  unitPrice: string | null;
  discountPercent: string | null;
  gstRate: string | null;
  netAmount: string | null;
  taxAmount: string | null;
  lineTotal: string | null;
}
export interface SalesOrder {
  warehouseCode?: string;
  warehouseName?: string;
  id: string;
  orderNumber: string;
  customerId: string;
  warehouseId: string;
  status: string;
  netTotal: string | null;
  taxTotal: string | null;
  orderTotal: string | null;
  lines: SalesOrderLine[];
  version: number;
  createdAt: string;
}
export interface SalesOrderPage {
  content: SalesOrder[];
  page: number;
  size: number;
  totalElements: number;
}
export interface Dispatch {
  id: string;
  dispatchNumber: string;
  salesOrderId: string;
  warehouseId: string;
  status: string;
  dispatchedAt: string;
}
export interface SalesOrderQuery {
  warehouseId?: string;
  status?: string;
  page?: number;
  size?: number;
}
export interface SalesOrderCreate {
  customerId: string;
  warehouseId: string;
  idempotencyKey: string;
  lines: { productId: string; unitCode: string; quantity: string; discountPercent: string }[];
  reason: string;
}
export interface DispatchCreate {
  idempotencyKey: string;
  reason: string;
  lines: { orderLineId: string; quantity: string }[];
}

@Injectable({ providedIn: 'root' })
export class SalesOrderApiService {
  customerOptions(search:string,page:number,size:number) {
    return this.http.get<{content:{id:string;customerCode:string;legalName:string}[];page:number;size:number;totalElements:number}>(
      '/api/sales-orders/customer-options',{params:{search,page,size}}
    );
  }
  private readonly http = inject(HttpClient);
  list(query: SalesOrderQuery = {}): Observable<SalesOrderPage> {
    let params = new HttpParams();
    for (const [k, v] of Object.entries(query))
      if (v !== undefined && v !== '') params = params.set(k, String(v));
    return this.http.get<SalesOrderPage>('/api/sales-orders', { params });
  }
  get(id: string): Observable<SalesOrder> {
    return this.http.get<SalesOrder>(`/api/sales-orders/${encodeURIComponent(id)}`);
  }
  create(body: SalesOrderCreate): Observable<SalesOrder> {
    return this.http.post<SalesOrder>('/api/sales-orders', body);
  }
  submit(id: string, expectedVersion: number, reason: string): Observable<SalesOrder> {
    return this.http.post<SalesOrder>(`/api/sales-orders/${encodeURIComponent(id)}/submissions`, {
      expectedVersion,
      reason,
    });
  }
  decide(
    id: string,
    expectedVersion: number,
    outcome: 'APPROVED' | 'REJECTED',
    reason: string,
  ): Observable<SalesOrder> {
    return this.http.post<SalesOrder>(
      `/api/sales-orders/${encodeURIComponent(id)}/approval-decisions`,
      { expectedVersion, outcome, reason },
    );
  }
  clearPayment(id: string, externalReference: string, reason: string): Observable<SalesOrder> {
    return this.http.post<SalesOrder>(
      `/api/sales-orders/${encodeURIComponent(id)}/payment-clearances`,
      { externalReference, reason },
    );
  }
  cancel(id: string, expectedVersion: number, reason: string): Observable<SalesOrder> {
    return this.http.post<SalesOrder>(`/api/sales-orders/${encodeURIComponent(id)}/cancellations`, {
      expectedVersion,
      reason,
    });
  }
  dispatch(id: string, body: DispatchCreate): Observable<Dispatch> {
    return this.http.post<Dispatch>(`/api/sales-orders/${encodeURIComponent(id)}/dispatches`, body);
  }
}
