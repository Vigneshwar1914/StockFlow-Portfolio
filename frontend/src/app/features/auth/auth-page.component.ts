import { Component, computed, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { AbstractControl, NonNullableFormBuilder, ReactiveFormsModule, ValidationErrors, Validators } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { Observable, finalize } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';

type AuthMode = 'login' | 'forgot' | 'activation-request' | 'recovery-sent' | 'reset-password' | 'reset-success' | 'activate' | 'activation-success' | 'link-error' | 'change-password' | 'change-password-done';

function activationCodeValidator(control: AbstractControl): ValidationErrors | null {
  return /^[A-Za-z0-9_-]{43}$/.test(String(control.value ?? '').trim()) ? null : { pattern: true };
}

@Component({
  selector: 'app-auth-page',
  imports: [ReactiveFormsModule, RouterLink],
  templateUrl: './auth-page.component.html',
  styleUrl: './auth-page.component.scss',
})
export class AuthPageComponent {
  private readonly fb = inject(NonNullableFormBuilder);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  readonly mode = this.route.snapshot.data['mode'] as AuthMode;
  private readonly activationLinkToken = this.readActivationLinkToken();
  readonly activationLinkError = this.route.snapshot.queryParamMap.get('flow') === 'activation';
  readonly busy = signal(false);
  readonly error = signal('');
  readonly showPassword = signal(false);
  readonly title = computed(() => ({
    login: 'Sign in to your workspace', forgot: 'Reset your password', 'activation-request': 'Activate your account',
    'recovery-sent': 'Check your inbox', 'reset-password': 'Choose a new password', 'reset-success': 'Password updated',
    activate: 'Set up your account', 'activation-success': 'Account activated', 'link-error': 'This link is unavailable',
    'change-password': 'Change password', 'change-password-done': 'Password changed',
  })[this.mode]);
  readonly subtitle = computed(() => ({
    login: 'Enter your work email and password to continue.', forgot: 'Enter your work email and we’ll send a reset link if an account matches.',
    'activation-request': 'Enter your work email and we’ll send an activation link and single-use code if an account is waiting.',
    'recovery-sent': 'If an account matches that email, instructions are on their way. You can safely close this page.',
    'reset-password': 'Use a new password you have not used before.', 'reset-success': 'Your password is ready. Sign in with your new credentials.',
    activate: this.activationLinkToken
      ? 'Create a strong password to finish setting up your StockFlow account.'
      : 'Enter the single-use activation code from your email, then create a strong password.',
    'activation-success': 'Your account is active. Sign in to get started.',
    'link-error': this.activationLinkError
      ? 'This activation link or code may have expired or already been used. Request a fresh activation email to continue.'
      : 'This link may have expired or already been used. Request a fresh link to continue.',
    'change-password': 'Choose a new password for your account.', 'change-password-done': 'Your password changed and your sessions were signed out. Sign in again.',
  })[this.mode]);

  readonly form = this.fb.group({
    email: ['', [Validators.required, Validators.email, Validators.maxLength(254)]],
    password: ['', [Validators.required, Validators.maxLength(256)]],
    currentPassword: ['', [Validators.required, Validators.maxLength(256)]],
    activationCode: [''],
    newPassword: ['', [Validators.required, Validators.minLength(15), Validators.maxLength(128)]],
    confirmPassword: ['', Validators.required],
  });

  constructor() {
    const controls = this.form.controls;
    Object.values(controls).forEach((control) => { control.clearValidators(); control.updateValueAndValidity({ emitEvent: false }); });
    if (this.mode === 'login') {
      controls.email.setValidators([Validators.required, Validators.email, Validators.maxLength(254)]);
      controls.password.setValidators([Validators.required, Validators.maxLength(256)]);
    } else if (this.mode === 'forgot' || this.mode === 'activation-request') {
      controls.email.setValidators([Validators.required, Validators.email, Validators.maxLength(254)]);
    } else if (this.mode === 'reset-password' || this.mode === 'activate' || this.mode === 'change-password') {
      if (this.mode === 'change-password') controls.currentPassword.setValidators([Validators.required, Validators.maxLength(256)]);
      if (this.mode === 'activate' && !this.activationLinkToken) {
        controls.activationCode.setValidators([Validators.required, activationCodeValidator]);
      }
      controls.newPassword.setValidators([Validators.required, Validators.minLength(15), Validators.maxLength(128)]);
      controls.confirmPassword.setValidators([Validators.required]);
    }
    Object.values(controls).forEach((control) => control.updateValueAndValidity({ emitEvent: false }));
    if (this.mode === 'reset-password' && !this.token) {
      void this.router.navigate(['/auth/link-error']);
    }
    if (this.mode === 'activate' && this.activationLinkToken) this.clearActivationSecretFromAddressBar();
  }

  get token(): string {
    if (this.mode === 'activate') return this.activationLinkToken || this.form.controls.activationCode.value.trim();
    return this.route.snapshot.queryParamMap.get('token') ?? '';
  }
  get isPasswordForm(): boolean { return ['reset-password', 'activate', 'change-password'].includes(this.mode); }
  get isMessageScreen(): boolean { return ['recovery-sent', 'reset-success', 'activation-success', 'link-error', 'change-password-done'].includes(this.mode); }
  togglePasswordVisibility(): void { this.showPassword.update((visible) => !visible); }

  submit(): void {
    this.error.set('');
    if (this.form.invalid) { this.form.markAllAsTouched(); return; }
    const value = this.form.getRawValue();
    if (this.isPasswordForm && value.newPassword !== value.confirmPassword) {
      this.form.controls.confirmPassword.setErrors({ mismatch: true });
      this.form.controls.confirmPassword.markAsTouched();
      return;
    }
    this.busy.set(true);

    const request: Observable<unknown> = this.mode === 'login'
      ? this.auth.login({ email: value.email.trim(), password: value.password })
      : this.mode === 'forgot'
        ? this.auth.requestPasswordReset(value.email.trim())
        : this.mode === 'activation-request'
          ? this.auth.requestActivation(value.email.trim())
          : this.mode === 'reset-password'
          ? this.auth.resetPassword(this.token, value.newPassword)
            : this.mode === 'activate'
            ? this.auth.activateAccount(this.token, value.newPassword)
              : this.auth.changePassword(value.currentPassword, value.newPassword);

    request.pipe(finalize(() => this.busy.set(false))).subscribe({
      next: () => {
        if (this.mode === 'login') {
          const returnUrl = this.route.snapshot.queryParamMap.get('returnUrl');
          const destination = returnUrl?.startsWith('/') && !returnUrl.startsWith('//') ? returnUrl : '/dashboard';
          void this.router.navigateByUrl(destination);
        } else if (this.mode === 'forgot' || this.mode === 'activation-request') {
          void this.router.navigate(['/auth/recovery-sent']);
        } else if (this.mode === 'reset-password') {
          void this.router.navigate(['/auth/reset-success']);
        } else if (this.mode === 'activate') {
          void this.router.navigate(['/auth/activation-success']);
        } else {
          void this.router.navigate(['/auth/change-password-done']);
        }
        this.form.controls.password.setValue('');
        this.form.controls.currentPassword.setValue('');
        this.form.controls.activationCode.setValue('');
        this.form.controls.newPassword.setValue('');
        this.form.controls.confirmPassword.setValue('');
      },
      error: (failure: unknown) => {
        if ((this.mode === 'reset-password' || this.mode === 'activate') && failure instanceof HttpErrorResponse
          && failure.status === 400 && failure.error?.detail === 'Account request is invalid or expired.') {
          void this.router.navigate(['/auth/link-error'], {
            queryParams: this.mode === 'activate' ? { flow: 'activation' } : {},
          });
          return;
        }
        this.error.set(this.errorMessage(failure));
      },
    });
  }

  private errorMessage(error: unknown): string {
    if (error instanceof HttpErrorResponse) {
      if (error.status === 0) return 'StockFlow could not reach the server. Check your connection and try again.';
      if (error.status === 401 && this.mode === 'login') return 'Email or password could not be verified.';
      if (error.status === 403 && error.error === 'Invalid CORS request') {
        return 'This browser origin is not allowed. Open StockFlow from the approved HTTPS address.';
      }
      if (error.status === 403) return 'Your session or security token expired. Refresh the page and try again.';
      if (error.status === 429) return 'Too many attempts. Wait a little and try again.';
      return typeof error.error?.detail === 'string' ? error.error.detail : 'We could not complete that request. Review your details and try again.';
    }
    return 'We could not complete that request. Try again.';
  }

  private readActivationLinkToken(): string {
    if (this.mode !== 'activate') return '';
    const queryToken = this.route.snapshot.queryParamMap.get('token');
    if (queryToken) return queryToken;
    return new URLSearchParams(this.route.snapshot.fragment ?? '').get('token') ?? '';
  }

  private clearActivationSecretFromAddressBar(): void {
    if (typeof window === 'undefined') return;
    const current = new URL(window.location.href);
    current.searchParams.delete('token');
    current.hash = '';
    window.history.replaceState(window.history.state, '', `${current.pathname}${current.search}`);
  }
}
