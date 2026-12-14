import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { ActivatedRoute } from '@angular/router';
import { Router } from '@angular/router';
import { NEVER } from 'rxjs';
import { throwError } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';
import { AuthService } from '../../core/auth/auth.service';
import { AuthPageComponent } from './auth-page.component';

describe('AuthPageComponent approved workspace layout', () => {
  async function render(mode: string, options: { queryToken?: string | null; fragment?: string | null; auth?: Record<string, unknown> } = {}) {
    await TestBed.configureTestingModule({
      imports: [AuthPageComponent],
      providers: [
        provideRouter([]),
        { provide: ActivatedRoute, useValue: { snapshot: {
          data: { mode },
          queryParamMap: { get: (key: string) => key === 'token' ? options.queryToken ?? null : null },
          fragment: options.fragment ?? null,
        } } },
        { provide: AuthService, useValue: options.auth ?? {} },
      ],
    }).compileComponents();
    const fixture = TestBed.createComponent(AuthPageComponent);
    fixture.detectChanges();
    return fixture;
  }

  it('renders the approved provisioned-access layout and email-only login affordance', async () => {
    const fixture = await render('login');
    const text = fixture.nativeElement.textContent as string;

    expect(text).toContain('Smart Inventory, Procurement & Order Management System');
    expect(text).toContain('OPERATIONS WORKSPACE');
    expect(text).toContain('Accounts and permissions are provisioned by your organization administrator.');
    expect(text).toContain('Sign in to your workspace');
    expect(fixture.nativeElement.querySelector('#email')?.getAttribute('type')).toBe('email');
    expect(text).not.toContain('Create an account');
    expect(text).not.toContain('Register');
  });

  it('keeps activation requests explicitly available only through the supported activation flow', async () => {
    const fixture = await render('activation-request');
    expect(fixture.nativeElement.textContent).toContain('Send activation email');
    expect(fixture.nativeElement.querySelector('#email')).not.toBeNull();
    expect(fixture.nativeElement.textContent).toContain('single-use code');
    expect(fixture.nativeElement.querySelector('a[href="/auth/activate"]')?.textContent).toContain('Enter an activation code');
  });

  it('accepts an existing activation code and submits it only when the user activates', async () => {
    const activationCode = 'A'.repeat(43);
    const activateAccount = vi.fn(() => NEVER);
    const login = vi.fn();
    const fixture = await render('activate', { auth: { activateAccount, login } });
    const component = fixture.componentInstance;

    expect(fixture.nativeElement.querySelector('#activationCode')).not.toBeNull();
    expect(activateAccount).not.toHaveBeenCalled();
    component.form.controls.activationCode.setValue(activationCode);
    component.form.controls.newPassword.setValue('A secure passphrase 2026');
    component.form.controls.confirmPassword.setValue('A secure passphrase 2026');
    component.submit();

    expect(activateAccount).toHaveBeenCalledWith(activationCode, 'A secure passphrase 2026');
    expect(login).not.toHaveBeenCalled();
  });

  it('accepts the activation token from a URL fragment without consuming it on page load', async () => {
    const activationCode = 'B'.repeat(43);
    const activateAccount = vi.fn(() => NEVER);
    const fixture = await render('activate', { fragment: `token=${activationCode}`, auth: { activateAccount } });
    const component = fixture.componentInstance;

    expect(fixture.nativeElement.querySelector('#activationCode')).toBeNull();
    expect(activateAccount).not.toHaveBeenCalled();
    component.form.controls.newPassword.setValue('Another secure passphrase 2026');
    component.form.controls.confirmPassword.setValue('Another secure passphrase 2026');
    component.submit();

    expect(activateAccount).toHaveBeenCalledWith(activationCode, 'Another secure passphrase 2026');
  });

  it('trims copied activation-code whitespace before validating and submitting', async () => {
    const activationCode = 'C'.repeat(43);
    const activateAccount = vi.fn(() => NEVER);
    const fixture = await render('activate', { auth: { activateAccount } });
    const component = fixture.componentInstance;

    component.form.controls.activationCode.setValue(`  ${activationCode}\n`);
    component.form.controls.newPassword.setValue('A secure passphrase 2026');
    component.form.controls.confirmPassword.setValue('A secure passphrase 2026');
    expect(component.form.controls.activationCode.errors).toBeNull();
    expect(component.form.controls.activationCode.valid).toBe(true);
    expect(component.form.valid).toBe(true);
    component.submit();

    expect(activateAccount).toHaveBeenCalledWith(activationCode, 'A secure passphrase 2026');
  });

  it('shows the unavailable-link screen only for the backend invalid-or-expired response', async () => {
    const activateAccount = vi.fn(() => throwError(() => new HttpErrorResponse({
      status: 400,
      error: { detail: 'Account request is invalid or expired.' },
    })));
    const fixture = await render('activate', { auth: { activateAccount } });
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    const component = fixture.componentInstance;
    component.form.controls.activationCode.setValue('D'.repeat(43));
    component.form.controls.newPassword.setValue('A secure passphrase 2026');
    component.form.controls.confirmPassword.setValue('A secure passphrase 2026');

    component.submit();

    expect(navigate).toHaveBeenCalledWith(['/auth/link-error'], { queryParams: { flow: 'activation' } });
  });

  it('keeps CSRF failures on the activation form instead of claiming the code expired', async () => {
    const activateAccount = vi.fn(() => throwError(() => new HttpErrorResponse({
      status: 403,
      error: { detail: 'Access is denied.' },
    })));
    const fixture = await render('activate', { auth: { activateAccount } });
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    const component = fixture.componentInstance;
    component.form.controls.activationCode.setValue('E'.repeat(43));
    component.form.controls.newPassword.setValue('A secure passphrase 2026');
    component.form.controls.confirmPassword.setValue('A secure passphrase 2026');

    component.submit();

    expect(navigate).not.toHaveBeenCalled();
    expect(component.error()).toBe('Your session or security token expired. Refresh the page and try again.');
  });

  it('reports a rejected browser origin separately from a CSRF failure', async () => {
    const activateAccount = vi.fn(() => throwError(() => new HttpErrorResponse({
      status: 403,
      error: 'Invalid CORS request',
    })));
    const fixture = await render('activate', { auth: { activateAccount } });
    const component = fixture.componentInstance;
    component.form.controls.activationCode.setValue('G'.repeat(43));
    component.form.controls.newPassword.setValue('A secure passphrase 2026');
    component.form.controls.confirmPassword.setValue('A secure passphrase 2026');

    component.submit();

    expect(component.error()).toBe('This browser origin is not allowed. Open StockFlow from the approved HTTPS address.');
  });

  it('keeps rate-limit failures on the activation form', async () => {
    const activateAccount = vi.fn(() => throwError(() => new HttpErrorResponse({ status: 429 })));
    const fixture = await render('activate', { auth: { activateAccount } });
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    const component = fixture.componentInstance;
    component.form.controls.activationCode.setValue('F'.repeat(43));
    component.form.controls.newPassword.setValue('A secure passphrase 2026');
    component.form.controls.confirmPassword.setValue('A secure passphrase 2026');

    component.submit();

    expect(navigate).not.toHaveBeenCalled();
    expect(component.error()).toBe('Too many attempts. Wait a little and try again.');
  });
});
