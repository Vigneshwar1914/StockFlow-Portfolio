import { of, throwError } from 'rxjs';
import { TestBed } from '@angular/core/testing';
import { AuditApiService } from './audit-api.service';
import { AuditPageComponent } from './audit-page.component';
import { EmployeeApiService } from '../employees/employee-api.service';

describe('AuditPageComponent', () => {
  it('renders the resolved actor name, redacts email, and retains exact identifiers in read-only details', () => {
    TestBed.configureTestingModule({ imports: [AuditPageComponent], providers: [
      { provide: AuditApiService, useValue: { list: () => of({ content: [{ id: 'e1', occurredAt: '2026-12-07T00:00:00Z', actorId: 'actor-id', actorEmail: 'private@example.test', authorizationContext: 'SECURITY', resourceType: 'SECURITY', resourceId: null, action: 'LOGIN_SUCCESS', reason: 'SUCCEEDED', correlationId: null }], page: 0, size: 25, totalElements: 1, totalPages: 1 }) } },
      { provide: EmployeeApiService, useValue: { get: () => of({ id: 'actor-id', firstName: 'Ada', lastName: 'Lovelace', employeeCode: 'E-42' }) } },
    ] });
    const fixture = TestBed.createComponent(AuditPageComponent); fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Login successful'); expect(fixture.nativeElement.textContent).toContain('Ada Lovelace'); expect(fixture.nativeElement.textContent).not.toContain('private@example.test');
    fixture.nativeElement.querySelector('.text-button').click(); fixture.detectChanges(); expect(fixture.nativeElement.querySelector('[role="dialog"][aria-modal="true"]')).toBeTruthy(); expect(fixture.nativeElement.textContent).toContain('SUCCEEDED'); expect(fixture.nativeElement.textContent).toContain('actor-id'); expect(fixture.nativeElement.textContent).toContain('Not recorded'); expect(fixture.nativeElement.querySelectorAll('.event-drawer .copy').length).toBe(2);
    expect(fixture.nativeElement.querySelector('input')).toBeTruthy();
  });
  it('summarizes a singleton organization change and shows the reason once', () => {
    const event = { id: 'e2', occurredAt: '2026-12-08T12:00:00Z', actorId: null,
      authorizationContext: 'SUPER_ADMIN:GLOBAL', resourceType: 'ORGANIZATION_SETTINGS',
      resourceId: '00000000-0000-0000-0000-000000000001', action: 'SETTINGS_UPDATED',
      reason: 'Adjust local business time', correlationId: null };
    TestBed.configureTestingModule({ imports: [AuditPageComponent], providers: [
      { provide: AuditApiService, useValue: { list: () => of({ content: [event], page: 0, totalPages: 1, totalElements: 1 }) } },
      { provide: EmployeeApiService, useValue: {} },
    ] });
    const fixture = TestBed.createComponent(AuditPageComponent); fixture.detectChanges();
    const table = fixture.nativeElement.querySelector('table');
    expect(table.textContent).not.toContain('Record 00000000');
    expect(table.textContent).toContain('Super Admin \u00b7 Global');
    table.querySelector('button').click(); fixture.detectChanges();
    const drawer = fixture.nativeElement.querySelector('[role="dialog"]');
    expect(drawer.textContent.split(event.reason)).toHaveLength(2);
    expect(drawer.querySelector('details').open).toBe(false);
  });

  it('keeps a recoverable error and prevents duplicate requests while loading', () => {
    let requests = 0; TestBed.configureTestingModule({ imports: [AuditPageComponent], providers: [{ provide: AuditApiService, useValue: { list: () => { requests++; return throwError(() => new Error('no access')); } } }] });
    const fixture = TestBed.createComponent(AuditPageComponent); fixture.detectChanges(); expect(requests).toBe(1); expect(fixture.nativeElement.textContent).toContain('Audit history could not be loaded');
  });
  it('validates date ranges before sending a filtered request', () => {
    const list = vi.fn(() => of({ content: [], page: 0, size: 25, totalElements: 0, totalPages: 0 }));
    TestBed.configureTestingModule({ imports: [AuditPageComponent], providers: [{ provide: AuditApiService, useValue: { list } }] });
    const fixture = TestBed.createComponent(AuditPageComponent); fixture.detectChanges(); const component = fixture.componentInstance;
    component.from.set('2026-12-02'); component.to.set('2026-12-01'); component.load();
    expect(list).toHaveBeenCalledTimes(1); expect(component.error()).toContain('on or before');
  });
});
