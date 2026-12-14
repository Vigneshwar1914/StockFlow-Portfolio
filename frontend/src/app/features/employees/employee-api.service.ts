import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, switchMap } from 'rxjs';

export type EmployeeRole = 'SUPER_ADMIN' | 'INVENTORY_MANAGER' | 'PROCUREMENT_MANAGER' | 'WAREHOUSE_STAFF' | 'SALES_MANAGER' | 'AUDITOR';
export type EmployeeLifecycle = 'PENDING_ACTIVATION' | 'ACTIVE' | 'DEACTIVATED';

export interface EmployeeRecord {
  id: string; employeeCode: string; email: string; firstName: string; lastName: string | null;
  phone: string | null; designation: string | null; lifecycleStatus: EmployeeLifecycle; accountLocked: boolean;
}
export interface EmployeePage { items: EmployeeRecord[]; page: number; size: number; total: number }
export interface EmployeeListFilters {
  search?: string; lifecycle?: EmployeeLifecycle; role?: EmployeeRole; warehouse?: string; page?: number; size?: number;
}
export interface EmployeeCreate {
  employeeCode: string; email: string; firstName: string; lastName: string | null; phone: string | null; designation: string | null;
}
export interface EmployeeProfile { firstName: string; lastName: string | null; phone: string | null; designation: string | null }
export interface AssignmentHistoryEntry {
  id: string; role: EmployeeRole | null; warehouseId: string | null; assignedAt: string; revokedAt: string | null;
  assignedBy: string | null; revokedBy: string | null;
}
export interface GlobalGrant {
  id: string; role: EmployeeRole; grantedAt: string; revokedAt: string | null; grantedBy: string | null; revokedBy: string | null;
}

interface CsrfResponse { headerName: string; token: string }

@Injectable({ providedIn: 'root' })
export class EmployeeApiService {
  private readonly http = inject(HttpClient);

  list(filters: EmployeeListFilters = {}): Observable<EmployeePage> {
    let params = new HttpParams();
    for (const key of ['search', 'lifecycle', 'role', 'warehouse', 'page', 'size'] as const) {
      const value = filters[key];
      if (value !== undefined && value !== '') params = params.set(key, String(value));
    }
    return this.http.get<EmployeePage>('/api/employees', { params });
  }

  get(id: string): Observable<EmployeeRecord> { return this.http.get<EmployeeRecord>(`/api/employees/${encodeURIComponent(id)}`); }
  create(value: EmployeeCreate): Observable<EmployeeRecord> {
    return this.mutate((headers) => this.http.post<EmployeeRecord>('/api/employees', value, { headers, withCredentials: true }));
  }
  update(id: string, value: EmployeeProfile): Observable<EmployeeRecord> {
    return this.mutate((headers) => this.http.put<EmployeeRecord>(`/api/employees/${encodeURIComponent(id)}/profile`, value, { headers, withCredentials: true }));
  }
  assignmentHistory(id: string): Observable<AssignmentHistoryEntry[]> { return this.http.get<AssignmentHistoryEntry[]>(`/api/employees/${encodeURIComponent(id)}/assignment-history`); }
  globalGrants(id: string): Observable<GlobalGrant[]> { return this.http.get<GlobalGrant[]>(`/api/employees/${encodeURIComponent(id)}/global-grants`); }
  resendActivation(id: string): Observable<void> {
    return this.mutate((headers) => this.http.post<void>(`/api/employees/${encodeURIComponent(id)}/activation-requests`, {}, { headers, withCredentials: true }));
  }
  deactivate(id: string): Observable<void> {
    return this.mutate((headers) => this.http.post<void>(`/api/employees/${encodeURIComponent(id)}/deactivation`, {}, { headers, withCredentials: true }));
  }
  reactivate(id: string): Observable<void> {
    return this.mutate((headers) => this.http.post<void>(`/api/employees/${encodeURIComponent(id)}/reactivation`, {}, { headers, withCredentials: true }));
  }
  setLocked(id: string, locked: boolean): Observable<void> {
    return this.mutate((headers) => this.http.put<void>(`/api/employees/${encodeURIComponent(id)}/account-lock`, { locked }, { headers, withCredentials: true }));
  }
  revokeSessions(id: string): Observable<void> {
    return this.mutate((headers) => this.http.post<void>(`/api/employees/${encodeURIComponent(id)}/session-revocations`, {}, { headers, withCredentials: true }));
  }
  grantWarehouse(id: string, warehouseId: string): Observable<{ id: string }> {
    return this.mutate((headers) => this.http.post<{ id: string }>(`/api/employees/${encodeURIComponent(id)}/warehouse-assignments`, { warehouseId }, { headers, withCredentials: true }));
  }
  revokeWarehouse(id: string, assignmentId: string): Observable<void> {
    return this.mutate((headers) => this.http.delete<void>(`/api/employees/${encodeURIComponent(id)}/warehouse-assignments/${encodeURIComponent(assignmentId)}`, { headers, withCredentials: true }));
  }
  grantRole(id: string, role: EmployeeRole, warehouseId: string | null): Observable<{ id: string }> {
    return this.mutate((headers) => this.http.post<{ id: string }>(`/api/employees/${encodeURIComponent(id)}/role-assignments`, { role, warehouseId }, { headers, withCredentials: true }));
  }
  revokeRole(id: string, assignmentId: string): Observable<void> {
    return this.mutate((headers) => this.http.delete<void>(`/api/employees/${encodeURIComponent(id)}/role-assignments/${encodeURIComponent(assignmentId)}`, { headers, withCredentials: true }));
  }
  grantGlobal(id: string, role: Exclude<EmployeeRole, 'SUPER_ADMIN' | 'WAREHOUSE_STAFF'>, reason: string): Observable<{ id: string }> {
    return this.mutate((headers) => this.http.post<{ id: string }>(`/api/employees/${encodeURIComponent(id)}/global-grants`, { role, reason }, { headers, withCredentials: true }));
  }
  revokeGlobal(id: string, grantId: string, reason: string): Observable<void> {
    return this.mutate((headers) => this.http.delete<void>(`/api/employees/${encodeURIComponent(id)}/global-grants/${encodeURIComponent(grantId)}`, { headers, body: { reason }, withCredentials: true }));
  }
  reauthenticate(currentPassword: string): Observable<void> {
    return this.csrf().pipe(switchMap(({ token }) => this.http.post<void>('/api/auth/reauthenticate', { currentPassword }, {
      headers: new HttpHeaders({ 'X-XSRF-TOKEN': token }), withCredentials: true,
    })));
  }
  requestEmailChange(id: string, proposedEmail: string, currentPassword: string): Observable<void> {
    return this.mutate((headers) => this.http.post<void>(`/api/employees/${encodeURIComponent(id)}/email-change-requests`, { proposedEmail, currentPassword }, { headers, withCredentials: true }));
  }

  private mutate<T>(request: (headers: HttpHeaders) => Observable<T>): Observable<T> {
    return this.csrf().pipe(switchMap(({ token }) => request(new HttpHeaders({ 'X-XSRF-TOKEN': token }))));
  }
  private csrf(): Observable<CsrfResponse> { return this.http.get<CsrfResponse>('/api/auth/csrf', { withCredentials: true }); }
}
