import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export interface Customer {
  id: string;
  customerCode: string;
  legalName: string;
  contactName: string | null;
  email: string | null;
  phone: string | null;
  gstin: string | null;
  paymentTerms: string | null;
  billingLine1: string;
  billingLine2: string | null;
  billingCity: string;
  billingState: string;
  billingPostalCode: string;
  shippingLine1: string;
  shippingLine2: string | null;
  shippingCity: string;
  shippingState: string;
  shippingPostalCode: string;
  status: string;
  version: number;
}
export interface CustomerPage {
  content: Customer[];
  page: number;
  size: number;
  totalElements: number;
}
export interface CustomerQuery {
  search?: string;
  status?: string;
  page?: number;
  size?: number;
}
export interface CustomerWrite {
  legalName: string;
  contactName: string | null;
  email: string | null;
  phone: string | null;
  gstin: string | null;
  paymentTerms: string | null;
  billingLine1: string;
  billingLine2: string | null;
  billingCity: string;
  billingState: string;
  billingPostalCode: string;
  shippingLine1: string;
  shippingLine2: string | null;
  shippingCity: string;
  shippingState: string;
  shippingPostalCode: string;
}
export interface CustomerUpdate extends CustomerWrite {
  expectedVersion: number;
}

@Injectable({ providedIn: 'root' })
export class CustomerApiService {
  private readonly http = inject(HttpClient);
  list(query: CustomerQuery = {}): Observable<CustomerPage> {
    let params = new HttpParams();
    for (const [k, v] of Object.entries(query))
      if (v !== undefined && v !== '') params = params.set(k, String(v));
    return this.http.get<CustomerPage>('/api/customers', { params });
  }
  get(id: string): Observable<Customer> {
    return this.http.get<Customer>(`/api/customers/${encodeURIComponent(id)}`);
  }
  create(body: CustomerWrite): Observable<Customer> {
    return this.http.post<Customer>('/api/customers', body);
  }
  update(id: string, body: CustomerUpdate): Observable<Customer> {
    return this.http.put<Customer>(`/api/customers/${encodeURIComponent(id)}`, body);
  }
  submit(id: string, expectedVersion: number): Observable<Customer> {
    return this.http.post<Customer>(
      `/api/customers/${encodeURIComponent(id)}/approval-submissions`,
      { expectedVersion },
    );
  }
  decide(
    id: string,
    expectedVersion: number,
    outcome: 'APPROVED' | 'REJECTED',
    reason: string,
  ): Observable<Customer> {
    return this.http.post<Customer>(`/api/customers/${encodeURIComponent(id)}/approval-decisions`, {
      expectedVersion,
      outcome,
      reason,
    });
  }
  transition(
    id: string,
    action: 'suspend' | 'reinstate' | 'archive',
    expectedVersion: number,
    reason: string,
  ): Observable<Customer> {
    return this.http.post<Customer>(`/api/customers/${encodeURIComponent(id)}/${action}`, {
      expectedVersion,
      reason,
    });
  }
}
