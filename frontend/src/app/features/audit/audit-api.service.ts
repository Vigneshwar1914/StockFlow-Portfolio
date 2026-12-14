import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export interface AuditFilters { action?: string; resourceType?: string; actorId?: string; from?: string; to?: string; page?: number; size?: number }
export interface AuditEvent { id: string; occurredAt: string; actorId: string | null; actorEmail: string | null; authorizationContext: string; resourceType: string; resourceId: string | null; action: string; reason: string | null; correlationId: string | null }
export interface AuditPage { content: AuditEvent[]; page: number; size: number; totalElements: number; totalPages: number }

@Injectable({ providedIn: 'root' })
export class AuditApiService {
  private readonly http = inject(HttpClient);
  list(filters: AuditFilters): Observable<AuditPage> {
    let params = new HttpParams();
    for (const key of ['action', 'resourceType', 'actorId', 'from', 'to'] as const) {
      const value = filters[key]?.trim(); if (value) params = params.set(key, value);
    }
    return this.http.get<AuditPage>('/api/audit', { params: params.set('page', filters.page ?? 0).set('size', filters.size ?? 25) });
  }
}
