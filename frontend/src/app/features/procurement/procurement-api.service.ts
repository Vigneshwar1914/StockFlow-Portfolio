import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export interface PurchaseOrderLine { id: string; productId: string; sku: string; productName: string; mappingId: string; supplierOfferId: string; purchaseUnit: string; conversionFactor: string; orderedQuantity: string; fulfilledQuantity: string; outstandingQuantity: string; quotedUnitPrice: string | null; priceBasis: string | null; discountPercent: string; gstRate: string | null; netAmount: string | null; taxAmount: string | null; lineTotal: string | null }
export interface PurchaseOrder { id: string; orderNumber: string; supplierId: string; supplierName: string; warehouseId: string; status: string; expectedDeliveryDate: string; currency: string | null; netTotal: string | null; taxTotal: string | null; orderTotal?: string | number | null; createdBy: string; reviewerId: string | null; reason: string; decisionReason: string | null; cancelReason: string | null; createdAt: string; submittedAt: string | null; decidedAt: string | null; version: number; lines: PurchaseOrderLine[] }
export interface GoodsReceiptLine { id: string; purchaseOrderLineId: string; productId: string; sku: string; productName: string; deliveredQuantity: string; acceptedQuantity: string; damagedQuantity: string; rejectedQuantity: string; stockMovementId: string | null }
export interface GoodsReceipt { id: string; receiptNumber: string; purchaseOrderId: string; warehouseId: string; status: string; receivedBy: string; receivedAt: string; lines: GoodsReceiptLine[] }
export interface Page<T> { content: T[]; page: number; size: number; totalElements: number; totalPages: number }
export interface PurchaseOrderQuery { warehouseId?: string; supplierId?: string; status?: string; page?: number; size?: number }
export interface ReceiptQuery { warehouseId?: string; purchaseOrderId?: string; page?: number; size?: number }
export interface CreateOrderBody { supplierId: string; warehouseId: string; expectedDeliveryDate: string; idempotencyKey: string; reason: string; lines: { supplierOfferId: string; quantity: string; discountPercent: string }[] }
export interface CreateReceiptBody { purchaseOrderId: string; expectedOrderVersion: number; idempotencyKey: string; reason: string; lines: { purchaseOrderLineId: string; deliveredQuantity: string; acceptedQuantity: string; damagedQuantity: string; rejectedQuantity: string }[] }

@Injectable({ providedIn: 'root' })
export class ProcurementApiService {
  private readonly http = inject(HttpClient);
  purchaseOrders(query: PurchaseOrderQuery = {}): Observable<Page<PurchaseOrder>> { return this.http.get<Page<PurchaseOrder>>('/api/purchase-orders', { params: this.params(query) }); }
  purchaseOrder(id: string): Observable<PurchaseOrder> { return this.http.get<PurchaseOrder>(`/api/purchase-orders/${encodeURIComponent(id)}`); }
  createPurchaseOrder(body: CreateOrderBody): Observable<PurchaseOrder> { return this.http.post<PurchaseOrder>('/api/purchase-orders', body); }
  submit(id: string, expectedVersion: number, reason: string): Observable<PurchaseOrder> { return this.http.post<PurchaseOrder>(`/api/purchase-orders/${encodeURIComponent(id)}/submit`, { expectedVersion, reason }); }
  decide(id: string, expectedVersion: number, outcome: 'APPROVED' | 'REJECTED', reason: string): Observable<PurchaseOrder> { return this.http.post<PurchaseOrder>(`/api/purchase-orders/${encodeURIComponent(id)}/decision`, { expectedVersion, outcome, reason }); }
  cancel(id: string, expectedVersion: number, reason: string): Observable<PurchaseOrder> { return this.http.post<PurchaseOrder>(`/api/purchase-orders/${encodeURIComponent(id)}/cancel`, { expectedVersion, reason }); }
  receipts(query: ReceiptQuery = {}): Observable<Page<GoodsReceipt>> { return this.http.get<Page<GoodsReceipt>>('/api/goods-receipts', { params: this.params(query) }); }
  receipt(id: string): Observable<GoodsReceipt> { return this.http.get<GoodsReceipt>(`/api/goods-receipts/${encodeURIComponent(id)}`); }
  createReceipt(body: CreateReceiptBody): Observable<GoodsReceipt> { return this.http.post<GoodsReceipt>('/api/goods-receipts', body); }
  private params(query: object): HttpParams { let params = new HttpParams(); for (const [key, value] of Object.entries(query)) if (value !== undefined && value !== null && value !== '') params = params.set(key, String(value)); return params; }
}
