import { signal } from '@angular/core';
import { of, Subject, throwError } from 'rxjs';
import { TestBed } from '@angular/core/testing';
import { AuthService } from '../../core/auth/auth.service';
import { OrganizationSettings, SettingsApiService } from './settings-api.service';
import { SettingsPageComponent } from './settings-page.component';

describe('SettingsPageComponent', () => {
  const org = { organizationName: 'StockFlow', timeZone: 'UTC', version: 2 };
  const prefs = { colorScheme: 'SYSTEM' as const, localeCode: 'en-IN' as const, version: 1 };
  it('gates organization settings to Super Admin, confirms once, and submits actual direct-update contract', () => {
    const result = new Subject<OrganizationSettings>(); const updateOrganization = vi.fn(() => result);
    TestBed.configureTestingModule({ imports: [SettingsPageComponent], providers: [
      { provide: AuthService, useValue: { currentEmployee: signal({ id: 'admin', roles: [{ role: 'SUPER_ADMIN', warehouseId: null }] }) } },
      { provide: SettingsApiService, useValue: { organization: () => of(org), preferences: () => of(prefs), updateOrganization, updatePreferences: () => of(prefs) } },
    ] });
    const fixture = TestBed.createComponent(SettingsPageComponent); fixture.detectChanges(); const component = fixture.componentInstance;
    const review = fixture.nativeElement.querySelector('button[type="submit"]') as HTMLButtonElement;
    expect(review.disabled).toBe(true);
    component.reason.set('Reason only'); fixture.detectChanges();
    expect(review.disabled).toBe(true);
    const timeZoneInput = fixture.nativeElement.querySelector('input[name="timeZone"]') as HTMLInputElement;
    expect(timeZoneInput.getAttribute('list')).toBe('time-zone-options');
    expect(fixture.nativeElement.querySelector('#time-zone-options option[value="Asia/Kolkata"]')).not.toBeNull();
    component.orgName.set('Acme'); component.timeZone.set('Asia/Kolkata'); component.reason.set('Approved business rename'); component.requestOrganizationSave();
    expect(updateOrganization).not.toHaveBeenCalled(); expect(component.orgConfirm()).toBe(true); fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Current organization');
    expect(fixture.nativeElement.textContent).toContain('UTC');
    expect(fixture.nativeElement.textContent).toContain('Asia/Kolkata');
    component.confirmOrganizationSave(); component.confirmOrganizationSave();
    expect(component.orgBusy()).toBe(true); expect(updateOrganization).toHaveBeenCalledTimes(1); expect(updateOrganization).toHaveBeenCalledWith({ organizationName: 'Acme', timeZone: 'Asia/Kolkata', expectedVersion: 2, reason: 'Approved business rename' });
    result.next({ organizationName: 'Acme', timeZone: 'Asia/Kolkata', version: 3 }); result.complete(); expect(component.orgBusy()).toBe(false); expect(component.orgSuccess()).toContain('saved');
  });
  it('shows saved preferences truthfully without offering controls that have no visible effect', () => {
    TestBed.configureTestingModule({ imports: [SettingsPageComponent], providers: [
      { provide: AuthService, useValue: { currentEmployee: signal({ id: 'staff', roles: [{ role: 'WAREHOUSE_STAFF', warehouseId: 'w1' }] }) } },
      { provide: SettingsApiService, useValue: { organization: vi.fn(() => of(org)), preferences: () => of(prefs), updateOrganization: () => of(org), updatePreferences: () => throwError(() => new Error('conflict')) } },
    ] });
    const fixture = TestBed.createComponent(SettingsPageComponent); fixture.detectChanges(); const component = fixture.componentInstance;
    expect(component.canManageOrganization()).toBe(false); expect(fixture.nativeElement.textContent).toContain('Display preferences'); expect(fixture.nativeElement.textContent).not.toContain('Organization settings');
    expect(fixture.nativeElement.querySelector('select[name="scheme"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('select[name="locale"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('button[type="submit"]')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('Sage & Stone light');
    expect(fixture.nativeElement.textContent).toContain('English (India)');
  });
  it('does not request organization data for non-admin profiles', () => {
    const organization = vi.fn(() => of(org));
    TestBed.configureTestingModule({ imports: [SettingsPageComponent], providers: [
      { provide: AuthService, useValue: { currentEmployee: signal({ id: 'staff', roles: [{ role: 'AUDITOR', warehouseId: null }] }) } },
      { provide: SettingsApiService, useValue: { organization, preferences: () => of(prefs), updateOrganization: () => of(org), updatePreferences: () => of(prefs) } },
    ] });
    const fixture = TestBed.createComponent(SettingsPageComponent); fixture.detectChanges(); expect(organization).not.toHaveBeenCalled();
  });
  it('warns before navigation when organization settings are edited but not saved', async () => {
    TestBed.configureTestingModule({ imports: [SettingsPageComponent], providers: [
      { provide: AuthService, useValue: { currentEmployee: signal({ id: 'admin', roles: [{ role: 'SUPER_ADMIN', warehouseId: null }] }) } },
      { provide: SettingsApiService, useValue: { organization: () => of(org), preferences: () => of(prefs), updateOrganization: () => of(org), updatePreferences: () => of(prefs) } },
    ] });
    const fixture = TestBed.createComponent(SettingsPageComponent); fixture.detectChanges();
    fixture.componentInstance.timeZone.set('Asia/Kolkata');
    const decision = fixture.componentInstance.canDeactivate();
    await fixture.whenStable();
    const dialog = document.querySelector('[role="dialog"]')!;
    expect(dialog.textContent).toContain('You have unsaved organization changes');
    dialog.querySelector<HTMLButtonElement>('button[type="button"]')!.click();
    expect(await decision).toBe(false);
  });
});
