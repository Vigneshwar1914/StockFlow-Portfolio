import { HttpClient, HttpParams, HttpResponse } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, map } from 'rxjs';

export interface ReportFilters {
  warehouseId?: string;
  productId?: string;
  from?: string;
  to?: string;
  status?: string;
  page?: number;
  size?: number;
}

export interface ReportPage {
  report: string;
  headers: string[];
  content: Record<string, string | null>[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface ReportDownload {
  blob: Blob;
  filename: string;
  contentType: string;
}

@Injectable({ providedIn: 'root' })
export class ReportsApiService {
  private readonly http = inject(HttpClient);

  preview(name: string, filters: ReportFilters): Observable<ReportPage> {
    return this.http.get<ReportPage>(`/api/reports/${encodeURIComponent(name)}`, { params: this.params(filters, true) });
  }

  export(name: string, filters: ReportFilters, format: 'pdf' | 'xlsx'): Observable<ReportDownload> {
    const params = this.params(filters, false).set('format', format);
    return this.http.get(`/api/reports/${encodeURIComponent(name)}/export`, {
      params,
      observe: 'response',
      responseType: 'blob',
    }).pipe(map((response: HttpResponse<Blob>) => ({
      blob: response.body ?? new Blob(),
      filename: this.filename(response.headers.get('Content-Disposition')) ?? `${name}.${format}`,
      contentType: response.headers.get('Content-Type') ?? 'application/octet-stream',
    })));
  }

  private params(filters: ReportFilters, paginate: boolean): HttpParams {
    let params = new HttpParams();
    for (const key of ['warehouseId', 'productId', 'from', 'to', 'status'] as const) {
      const value = filters[key]?.trim();
      if (value) params = params.set(key, value);
    }
    if (paginate) params = params.set('page', filters.page ?? 0).set('size', filters.size ?? 25);
    return params;
  }

  private filename(disposition: string | null): string | null {
    const value = disposition?.match(/filename="?([^";]+)"?/i)?.[1]?.trim();
    if (!value || value.includes('/') || value.includes('\\') || value === '.' || value === '..') return null;
    return value.replace(/[\u0000-\u001f\u007f]/g, '');
  }
}
