import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, map } from 'rxjs';

export interface TransferLine {
  id: string;
  productId: string;
  sourceMappingId: string;
  destinationMappingId: string;
  requestedQuantity: string;
  dispatchedQuantity: string;
  receivedQuantity: string;
  cancelledQuantity: string;
  inTransitValue: string | null;
}
export interface StockTransfer {
  id: string;
  transferNumber: string;
  sourceWarehouseId: string;
  destinationWarehouseId: string;
  status: string;
  makerId: string;
  reviewerId: string | null;
  reason: string;
  decisionReason: string | null;
  cancelReason: string | null;
  createdAt: string;
  version: number;
  lines: TransferLine[];
}
export interface StockAdjustment {
  id: string;
  mappingId: string;
  warehouseId: string;
  status: string;
  sellableDelta: string;
  damagedDelta: string;
  quarantinedDelta: string;
  unitCost: string | null;
  expectedBalanceVersion: number;
  makerId: string;
  reviewerId: string | null;
  stockMovementId: string | null;
  reason: string;
  decisionReason: string | null;
  createdAt: string;
  decidedAt: string | null;
  version: number;
}
export interface OpeningStockEntry {
  id: string;
  mappingId: string;
  warehouseId: string;
  status: string;
  quantity: string;
  unitCost: string | null;
  expectedBalanceVersion: number;
  idempotencyKey: string;
  stockMovementId: string | null;
  makerId: string;
  reviewerId: string | null;
  reason: string;
  decisionReason: string | null;
  createdAt: string;
  decidedAt: string | null;
  version: number;
}
export type StockRecord = OpeningStockEntry | StockAdjustment;

export function isOpeningStock(record: StockRecord): record is OpeningStockEntry {
  return 'quantity' in record;
}

export interface StockPage<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}
export interface WarehouseFilter {
  warehouseId: string;
  status?: string;
  page?: number;
  size?: number;
}
export interface TransferCreate {
  idempotencyKey: string;
  sourceWarehouseId: string;
  destinationWarehouseId: string;
  lines: { productId: string; quantity: string }[];
  reason: string;
}
export interface TransferPost {
  idempotencyKey: string;
  lines: { transferLineId: string; quantity: string }[];
  reason: string;
}
export interface VersionReason {
  expectedVersion: number;
  reason: string;
}
export interface Decision extends VersionReason {
  outcome: 'APPROVED' | 'REJECTED';
}
export interface AdjustmentCreate {
  idempotencyKey: string;
  mappingId: string;
  warehouseId: string;
  expectedBalanceVersion: number;
  sellableDelta: string;
  damagedDelta: string;
  quarantinedDelta: string;
  unitCost: string | null;
  reason: string;
}
export interface OpeningStockCreate {
  mappingId: string;
  warehouseId: string;
  quantity: string;
  unitCost: string;
  expectedBalanceVersion: number;
  idempotencyKey: string;
  reason: string;
}

const decimalFields =
  'requestedQuantity|dispatchedQuantity|receivedQuantity|cancelledQuantity|inTransitValue|sellableDelta|damagedDelta|quarantinedDelta|unitCost|quantity';

@Injectable({ providedIn: 'root' })
export class StockOperationsApiService {
  private readonly http = inject(HttpClient);

  transfers(query: WarehouseFilter): Observable<StockPage<StockTransfer>> {
    return this.getLossless('/api/warehouse-transfers', this.params(query));
  }
  transfer(id: string): Observable<StockTransfer> {
    return this.getLossless(`/api/warehouse-transfers/${encodeURIComponent(id)}`);
  }
  createTransfer(body: TransferCreate): Observable<StockTransfer> {
    return this.postLossless('/api/warehouse-transfers', body);
  }
  submitTransfer(id: string, body: VersionReason): Observable<StockTransfer> {
    return this.postLossless(`/api/warehouse-transfers/${encodeURIComponent(id)}/submission`, body);
  }
  decideTransfer(id: string, body: Decision): Observable<StockTransfer> {
    return this.postLossless(
      `/api/warehouse-transfers/${encodeURIComponent(id)}/approval-decisions`,
      body,
    );
  }
  dispatch(id: string, body: TransferPost): Observable<StockTransfer> {
    return this.postLossless(`/api/warehouse-transfers/${encodeURIComponent(id)}/dispatches`, body);
  }
  receive(id: string, body: TransferPost): Observable<StockTransfer> {
    return this.postLossless(`/api/warehouse-transfers/${encodeURIComponent(id)}/receipts`, body);
  }
  cancelTransfer(id: string, body: VersionReason): Observable<StockTransfer> {
    return this.postLossless(
      `/api/warehouse-transfers/${encodeURIComponent(id)}/cancellation`,
      body,
    );
  }

  adjustments(query: WarehouseFilter): Observable<StockPage<StockAdjustment>> {
    return this.getLossless('/api/inventory/adjustments', this.params(query));
  }
  adjustment(id: string): Observable<StockAdjustment> {
    return this.getLossless(`/api/inventory/adjustments/${encodeURIComponent(id)}`);
  }
  createAdjustment(body: AdjustmentCreate): Observable<StockAdjustment> {
    return this.postLossless('/api/inventory/adjustments', body);
  }
  decideAdjustment(id: string, body: Decision): Observable<StockAdjustment> {
    return this.postLossless(
      `/api/inventory/adjustments/${encodeURIComponent(id)}/approval-decisions`,
      body,
    );
  }

  openingStock(query: WarehouseFilter): Observable<StockPage<OpeningStockEntry>> {
    return this.getLossless('/api/inventory/opening-stock', this.params(query));
  }
  openingStockEntry(id: string): Observable<OpeningStockEntry> {
    return this.getLossless(`/api/inventory/opening-stock/${encodeURIComponent(id)}`);
  }
  createOpeningStock(body: OpeningStockCreate): Observable<OpeningStockEntry> {
    return this.postLossless('/api/inventory/opening-stock', body);
  }
  decideOpeningStock(id: string, body: Decision): Observable<OpeningStockEntry> {
    return this.postLossless(
      `/api/inventory/opening-stock/${encodeURIComponent(id)}/approval-decisions`,
      body,
    );
  }

  private params(query: WarehouseFilter): HttpParams {
    let params = new HttpParams();
    for (const [key, value] of Object.entries(query)) {
      if (value !== undefined && value !== null && value !== '')
        params = params.set(key, String(value));
    }
    return params;
  }
  private getLossless<T>(url: string, params?: HttpParams): Observable<T> {
    return this.http
      .get(url, { params, responseType: 'text' })
      .pipe(map((body) => this.parse<T>(body)));
  }
  private postLossless<T>(url: string, body: unknown): Observable<T> {
    return this.http
      .post(url, body, { responseType: 'text' })
      .pipe(map((response) => this.parse<T>(response)));
  }
  private parse<T>(body: string): T {
    const exact = body.replace(
      new RegExp(`("(?:${decimalFields})"\\s*:\\s*)(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)`, 'g'),
      '$1"$2"',
    );
    return JSON.parse(exact) as T;
  }
}
