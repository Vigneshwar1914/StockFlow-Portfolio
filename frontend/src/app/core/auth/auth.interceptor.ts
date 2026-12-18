import { HttpErrorResponse, HttpHandlerFn, HttpInterceptorFn, HttpRequest } from '@angular/common/http';
import { HttpContextToken } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, switchMap, throwError } from 'rxjs';
import { AuthService } from './auth.service';
import { ToastService } from '../ui/toast.service';
import { UserActivitySignal } from './user-activity.signal';

export const AUTH_RETRIED = new HttpContextToken<boolean>(() => false);

function isPublicAuthRequest(url: string): boolean {
  return ['/api/auth/csrf', '/api/auth/login', '/api/auth/refresh', '/api/auth/activation/requests',
    '/api/auth/activation', '/api/auth/password-reset/requests', '/api/auth/password-reset',
    '/api/auth/forgot-password', '/api/auth/email-change'].some((path) => url.split('?')[0] === path);
}

function apiRequest<T>(request: HttpRequest<T>, token: string | null): HttpRequest<T> {
  const headers: Record<string, string> = { 'API-Version': '1.0' };
  if (!isPublicAuthRequest(request.url) && token) headers['Authorization'] = `Bearer ${token}`;
  return request.clone({ withCredentials: true, setHeaders: headers });
}

export const authInterceptor: HttpInterceptorFn = (request, next) => {
  if (!request.url.startsWith('/api/')) return next(request);

  const auth = inject(AuthService);
  const router = inject(Router);
  const toast = inject(ToastService);
  const activity = inject(UserActivitySignal);
  const outgoing = apiRequest(request, auth.accessToken());
  const sent = activity.isRecent() ? outgoing.clone({ setHeaders: { 'X-StockFlow-User-Activity': 'true' } }) : outgoing;

  return next(sent).pipe(catchError((error: unknown) => {
    if (error instanceof HttpErrorResponse && error.status === 401 && !isPublicAuthRequest(request.url)
      && !!auth.accessToken() && !request.context.get(AUTH_RETRIED)) {
      return auth.refreshSession().pipe(switchMap((restored) => {
        if (!restored) {
          auth.clearSession();
          void router.navigate(['/auth/login']);
          return throwError(() => error);
        }
        const retryRequest = apiRequest(request.clone({ context: request.context.set(AUTH_RETRIED, true) }), auth.accessToken());
        const retry = activity.isRecent()
          ? retryRequest.clone({ setHeaders: { 'X-StockFlow-User-Activity': 'true' } })
          : retryRequest;
        return next(retry);
      }));
    }

    if (error instanceof HttpErrorResponse && (error.status === 0 || error.status >= 500)) {
      toast.show(error.status === 0 ? 'StockFlow could not reach the server.' : 'The request could not be completed. Try again.');
    }
    return throwError(() => error);
  }));
};
