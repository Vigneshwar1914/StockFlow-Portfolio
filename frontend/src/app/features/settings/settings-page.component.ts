import { ActionDialogs } from '../../shared/action-dialog';
import { Component, HostListener, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { catchError, forkJoin, of } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { isGlobalSuperAdmin } from '../../core/auth/auth.models';
import { OrganizationSettings, ProfilePreferences, SettingsApiService } from './settings-api.service';

@Component({ selector: 'app-settings-page', imports: [FormsModule], templateUrl: './settings-page.component.html', styleUrl: './settings-page.component.scss' })
export class SettingsPageComponent {
  private readonly dialogs = inject(ActionDialogs);
  private readonly api = inject(SettingsApiService); private readonly auth = inject(AuthService);
  readonly canManageOrganization = computed(() => isGlobalSuperAdmin(this.auth.currentEmployee()));
  readonly organization = signal<OrganizationSettings | null>(null); readonly preferences = signal<ProfilePreferences | null>(null);
  readonly orgName = signal(''); readonly timeZone = signal(''); readonly reason = signal('');
  readonly scheme = signal<'SYSTEM'|'LIGHT'|'DARK'>('SYSTEM'); readonly locale = signal<'en-IN'|'en-US'>('en-IN');
  readonly timeZoneOptions: string[] = this.supportedTimeZones();
  readonly loading = signal(false); readonly orgBusy = signal(false); readonly prefBusy = signal(false);
  readonly orgConfirm = signal(false); readonly orgError = signal(''); readonly prefError = signal(''); readonly orgSuccess = signal(''); readonly prefSuccess = signal('');
  constructor() { this.reload(); }
  reload(): void {
    if (this.loading()) return; this.loading.set(true); this.orgError.set(''); this.prefError.set('');
    const org$ = this.canManageOrganization() ? this.api.organization() : of<OrganizationSettings | null>(null);
    forkJoin({ organization: org$.pipe(catchError(() => { this.orgError.set('Organization settings could not be loaded. Retry to continue.'); return of(null); })), preferences: this.api.preferences().pipe(catchError(() => { this.prefError.set('Your preferences could not be loaded. Retry to continue.'); return of(null); })) })
      .subscribe(({ organization, preferences }) => { this.loading.set(false); if (organization) { this.organization.set(organization); this.orgName.set(organization.organizationName); this.timeZone.set(organization.timeZone); } if (preferences) { this.preferences.set(preferences); this.scheme.set(preferences.colorScheme); this.locale.set(preferences.localeCode); } });
  }
  readonly canReview = computed(() => {
    const current = this.organization();
    const name = this.orgName().trim();
    const zone = this.timeZone().trim();
    return !!current && !!name && this.timeZoneOptions.includes(zone) && !!this.reason().trim()
      && (current.organizationName !== name || current.timeZone !== zone);
  });

  requestOrganizationSave(): void {
    this.orgError.set(''); if (!this.organization() || this.orgBusy()) return;
    if(!this.orgName().trim() || !this.timeZone().trim() || !this.reason().trim()){this.orgError.set('Enter an organization name, a time zone and a reason for the change.');return;}
    if (this.orgConfirm()) return;
    if (!this.timeZoneOptions.includes(this.timeZone().trim())) { this.orgError.set('Choose a supported time-zone ID from the suggestions.'); return; }
    if (this.orgName().trim() === this.organization()!.organizationName && this.timeZone().trim() === this.organization()!.timeZone) {this.orgError.set('Change the organization name or time zone before reviewing the update.');return;}
    this.orgConfirm.set(true);
  }
  cancelOrganizationSave(): void { if (!this.orgBusy()) this.orgConfirm.set(false); }
  confirmOrganizationSave(): void {
    const current = this.organization(); if (!current || this.orgBusy() || !this.orgConfirm() || !this.canReview()) return;
    this.orgBusy.set(true); this.orgError.set(''); this.orgSuccess.set('');
    this.api.updateOrganization({ organizationName: this.orgName().trim(), timeZone: this.timeZone().trim(), expectedVersion: current.version, reason: this.reason().trim() })
      .pipe(catchError((error: unknown) => { this.orgError.set(this.organizationSaveError(error)); return of(null); }))
      .subscribe(value => { this.orgBusy.set(false); this.orgConfirm.set(false); if (value) { this.organization.set(value); this.orgName.set(value.organizationName); this.timeZone.set(value.timeZone); this.reason.set(''); this.orgSuccess.set('Organization settings saved.'); } });
  }
  savePreferences(): void {
    const current = this.preferences(); if (!current || this.prefBusy() || (current.colorScheme === this.scheme() && current.localeCode === this.locale())) return;
    this.prefBusy.set(true); this.prefError.set(''); this.prefSuccess.set('');
    this.api.updatePreferences({ colorScheme: this.scheme(), localeCode: this.locale(), expectedVersion: current.version })
      .pipe(catchError(() => { this.prefError.set('Preferences were not saved. They may have changed elsewhere. Reload and try again.'); return of(null); }))
      .subscribe(value => { this.prefBusy.set(false); if (value) { this.preferences.set(value); this.scheme.set(value.colorScheme); this.locale.set(value.localeCode); this.prefSuccess.set('Preferences saved.'); } });
  }

  timeZoneLabel(zone: string): string {
    try {
      const name = new Intl.DateTimeFormat('en-IN', { timeZone: zone, timeZoneName: 'long' })
        .formatToParts(new Date()).find(part => part.type === 'timeZoneName')?.value;
      return name ? `${name} · ${zone}` : zone;
    } catch { return zone; }
  }

  savedThemeLabel(): string {
    switch (this.preferences()?.colorScheme) {
      case 'DARK': return 'Dark (saved, not applied)';
      case 'LIGHT': return 'Light';
      default: return 'Use system setting';
    }
  }

  savedLocaleLabel(): string {
    return this.preferences()?.localeCode === 'en-US' ? 'English (United States), saved' : 'English (India), saved';
  }

  canDeactivate(): boolean | Promise<boolean> {
    if (!this.hasUnsavedChanges()) return true;
    return this.dialogs.discard('You have unsaved organization changes. Leave this page?');
  }

  @HostListener('window:beforeunload', ['$event'])
  beforeUnload(event: BeforeUnloadEvent): void {
    if (!this.hasUnsavedChanges()) return;
    event.preventDefault();
    event.returnValue = '';
  }

  private hasUnsavedChanges(): boolean {
    const current = this.organization();
    return !!current && (this.orgConfirm() || this.orgName().trim() !== current.organizationName
      || this.timeZone().trim() !== current.timeZone || !!this.reason().trim());
  }

  private supportedTimeZones(): string[] {
    const intl = Intl as typeof Intl & { supportedValuesOf?: (key: 'timeZone') => string[] };
    return [...new Set(['UTC', 'Asia/Kolkata', ...(intl.supportedValuesOf?.('timeZone') ?? [])])].sort((left, right) => left.localeCompare(right, 'en-IN'));
  }

  private organizationSaveError(error: unknown): string {
    const status = (error as { status?: unknown } | null)?.status;
    if (status === 409) return 'Organization settings changed since they were loaded. Reload the latest values before trying again.';
    if (status === 400) return 'The organization name, supported time zone, or required reason is invalid.';
    return 'Organization settings could not be saved. Check the connection and retry.';
  }
}
