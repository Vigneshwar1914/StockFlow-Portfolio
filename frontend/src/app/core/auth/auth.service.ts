import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { Observable, catchError, defer, firstValueFrom, finalize, map, of, shareReplay, switchMap, tap } from 'rxjs';
import { AccessTokenResponse, CurrentEmployee, LoginCredentials } from './auth.models';

const API_HEADERS = new HttpHeaders({ 'API-Version': '1.0' });
interface CsrfResponse { headerName: 'X-XSRF-TOKEN'; token: string }

function csrfHeaders(token: string): HttpHeaders {
  return API_HEADERS.set('X-XSRF-TOKEN', token);
}

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  readonly accessToken = signal<string | null>(null);
  readonly currentEmployee = signal<CurrentEmployee | null>(null);
  private refreshInFlight: Observable<boolean> | null = null;

  private restorationInFlight: Observable<boolean> | null = null;

  login(credentials: LoginCredentials): Observable<CurrentEmployee> {
    return this.csrf().pipe(
      switchMap((csrf) => this.http.post<AccessTokenResponse>('/api/auth/login', credentials, {
        headers: csrfHeaders(csrf.token),
        withCredentials: true,
      })),
      tap((response) => this.accessToken.set(response.accessToken)),
      switchMap(() => this.loadCurrentEmployee()),
      tap((employee) => this.currentEmployee.set(employee)),
      catchError((error: unknown) => {
        this.clearSession();
        throw error;
      }),
    );
  }

  restoreSession(): Observable<boolean> {
    if (this.accessToken() && this.currentEmployee()) return of(true);
    if (this.restorationInFlight) return this.restorationInFlight;
    this.restorationInFlight = this.refreshSession().pipe(
      switchMap((valid) => valid
        ? this.loadCurrentEmployee().pipe(
            tap((employee) => this.currentEmployee.set(employee)),
            map(() => true),
            catchError(() => { this.clearSession(); return of(false); }),
          )
        : of(false)),
      finalize(() => { this.restorationInFlight = null; }),
      shareReplay({ bufferSize: 1, refCount: false }),
    );
    return this.restorationInFlight;
  }

  refreshSession(): Observable<boolean> {
    if (this.refreshInFlight) return this.refreshInFlight;

    let shared!: Observable<boolean>;
    const rotation = this.csrf().pipe(
      switchMap((csrf) => this.http.post<AccessTokenResponse>('/api/auth/refresh', {}, {
        headers: csrfHeaders(csrf.token),
        withCredentials: true,
      })),
      tap((response) => this.accessToken.set(response.accessToken)),
      map(() => true),
      catchError(() => { this.clearSession(); return of(false); }),
    );
    shared = defer(() => navigator.locks
      ? navigator.locks.request('stockflow-session-refresh', () => firstValueFrom(rotation))
      : rotation).pipe(
      finalize(() => { if (this.refreshInFlight === shared) this.refreshInFlight = null; }),
      shareReplay({ bufferSize: 1, refCount: false }),
    );
    this.refreshInFlight = shared;
    return shared;
  }

  logout(): Observable<void> {
    return this.csrf().pipe(
      switchMap((csrf) => this.http.post<void>('/api/auth/logout', {}, { headers: csrfHeaders(csrf.token), withCredentials: true })),
      catchError(() => of(void 0)),
      finalize(() => this.clearSession()),
    );
  }

  requestPasswordReset(email: string): Observable<void> {
    return this.csrf().pipe(switchMap((csrf) => this.http.post<void>('/api/auth/password-reset/requests', { email }, { headers: csrfHeaders(csrf.token), withCredentials: true })));
  }

  requestActivation(email: string): Observable<void> {
    return this.csrf().pipe(switchMap((csrf) => this.http.post<void>('/api/auth/activation/requests', { email }, { headers: csrfHeaders(csrf.token), withCredentials: true })));
  }

  resetPassword(token: string, newPassword: string): Observable<void> {
    return this.csrf().pipe(switchMap((csrf) => this.http.post<void>('/api/auth/password-reset', { token, newPassword }, { headers: csrfHeaders(csrf.token), withCredentials: true })));
  }

  activateAccount(token: string, newPassword: string): Observable<void> {
    return this.csrf().pipe(switchMap((csrf) => this.http.post<void>('/api/auth/activation', { token, newPassword }, { headers: csrfHeaders(csrf.token), withCredentials: true })));
  }

  changePassword(currentPassword: string, newPassword: string): Observable<void> {
    return this.csrf().pipe(
      switchMap((csrf) => this.http.post<void>('/api/auth/password-change', { currentPassword, newPassword }, { headers: csrfHeaders(csrf.token), withCredentials: true })),
      tap(() => this.clearSession()),
    );
  }

  clearSession(): void {
    this.accessToken.set(null);
    this.currentEmployee.set(null);
  }

  private csrf(): Observable<CsrfResponse> {
    return this.http.get<CsrfResponse>('/api/auth/csrf', { headers: API_HEADERS, withCredentials: true });
  }

  private loadCurrentEmployee(): Observable<CurrentEmployee> {
    return this.http.get<CurrentEmployee>('/api/employees/me', { headers: API_HEADERS, withCredentials: true });
  }
}
