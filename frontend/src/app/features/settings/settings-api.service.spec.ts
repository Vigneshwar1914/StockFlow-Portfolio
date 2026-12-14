import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { SettingsApiService } from './settings-api.service';

describe('SettingsApiService', () => {
  let api: SettingsApiService; let http: HttpTestingController;
  beforeEach(() => { TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] }); api = TestBed.inject(SettingsApiService); http = TestBed.inject(HttpTestingController); });
  afterEach(() => http.verify());
  it('uses exact organization settings endpoints and optimistic version/reason contract', () => {
    api.organization().subscribe(); http.expectOne('/api/settings/organization').flush({ organizationName: 'StockFlow', timeZone: 'UTC', version: 1 });
    api.updateOrganization({ organizationName: 'Acme', timeZone: 'Asia/Kolkata', expectedVersion: 1, reason: 'Rename' }).subscribe();
    const req = http.expectOne('/api/settings/organization'); expect(req.request.method).toBe('PUT'); expect(req.request.body).toEqual({ organizationName: 'Acme', timeZone: 'Asia/Kolkata', expectedVersion: 1, reason: 'Rename' }); req.flush({ organizationName: 'Acme', timeZone: 'Asia/Kolkata', version: 2 });
  });
  it('uses the self preferences endpoints and version contract', () => {
    api.preferences().subscribe(); http.expectOne('/api/settings/preferences/me').flush({ colorScheme: 'SYSTEM', localeCode: 'en-IN', version: 0 });
    api.updatePreferences({ colorScheme: 'DARK', localeCode: 'en-US', expectedVersion: 0 }).subscribe();
    const req = http.expectOne('/api/settings/preferences/me'); expect(req.request.method).toBe('PUT'); expect(req.request.body).toEqual({ colorScheme: 'DARK', localeCode: 'en-US', expectedVersion: 0 }); req.flush({ colorScheme: 'DARK', localeCode: 'en-US', version: 1 });
  });
});
