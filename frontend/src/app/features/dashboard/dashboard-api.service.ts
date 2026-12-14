import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { AlertPage, DashboardSummary } from './dashboard.models';

@Injectable({ providedIn: 'root' })
export class DashboardApiService {
  private readonly http = inject(HttpClient);

  dashboard(warehouseId?: string) {
    const params = warehouseId ? new HttpParams().set('warehouseId', warehouseId) : undefined;
    return this.http.get<DashboardSummary>('/api/dashboard', { params });
  }

  alerts(page = 0, size = 8, warehouseId?: string) {
    let params = new HttpParams().set('page', page).set('size', size);
    if (warehouseId) params = params.set('warehouseId', warehouseId);
    return this.http.get<AlertPage>('/api/alerts', { params });
  }
}
