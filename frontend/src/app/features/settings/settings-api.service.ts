import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export interface OrganizationSettings { organizationName: string; timeZone: string; version: number }
export interface ProfilePreferences { colorScheme: 'SYSTEM' | 'LIGHT' | 'DARK'; localeCode: 'en-IN' | 'en-US'; version: number }
@Injectable({ providedIn: 'root' })
export class SettingsApiService {
  private readonly http = inject(HttpClient);
  organization(): Observable<OrganizationSettings> { return this.http.get<OrganizationSettings>('/api/settings/organization'); }
  updateOrganization(value: Omit<OrganizationSettings, 'version'> & { expectedVersion: number; reason: string }): Observable<OrganizationSettings> { return this.http.put<OrganizationSettings>('/api/settings/organization', value); }
  preferences(): Observable<ProfilePreferences> { return this.http.get<ProfilePreferences>('/api/settings/preferences/me'); }
  updatePreferences(value: Omit<ProfilePreferences, 'version'> & { expectedVersion: number }): Observable<ProfilePreferences> { return this.http.put<ProfilePreferences>('/api/settings/preferences/me', value); }
}
