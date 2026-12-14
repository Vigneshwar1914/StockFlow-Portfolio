import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { AuditApiService } from './audit-api.service';

describe('AuditApiService', () => {
  let api: AuditApiService; let http: HttpTestingController;
  beforeEach(() => { TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] }); api = TestBed.inject(AuditApiService); http = TestBed.inject(HttpTestingController); });
  afterEach(() => http.verify());
  it('sends supported filters and bounded pagination to the read-only audit endpoint', () => {
    api.list({ action: 'LOGIN', resourceType: 'SECURITY', actorId: 'abc', from: '2026-01-01', to: '2026-01-02', page: 2, size: 50 }).subscribe();
    const req = http.expectOne(r => r.url === '/api/audit');
    expect(req.request.method).toBe('GET');
    expect(req.request.params.keys().sort()).toEqual(['action', 'actorId', 'from', 'page', 'resourceType', 'size', 'to'].sort());
    expect(req.request.params.get('page')).toBe('2'); expect(req.request.params.get('size')).toBe('50'); req.flush({ content: [], page: 2, size: 50, totalElements: 0, totalPages: 0 });
  });
  it('omits empty filter values and uses API pagination defaults', () => {
    api.list({ action: '  ' }).subscribe(); const req = http.expectOne(r => r.url === '/api/audit');
    expect(req.request.params.keys()).toEqual(['page', 'size']); expect(req.request.params.get('size')).toBe('25'); req.flush({ content: [], page: 0, size: 25, totalElements: 0, totalPages: 0 });
  });
});
