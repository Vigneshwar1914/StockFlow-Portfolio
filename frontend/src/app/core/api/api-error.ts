import { HttpErrorResponse } from '@angular/common/http';

export type ApiFailureKind = 'unauthorized' | 'forbidden' | 'not-found' | 'conflict' | 'validation' | 'unavailable' | 'unexpected';

export interface ApiFailure {
  kind: ApiFailureKind;
  status: number;
  title: string;
  message: string;
  detail: string | null;
  optimisticVersionConflict: boolean;
}

interface ProblemDetails {
  title?: unknown;
  detail?: unknown;
  status?: unknown;
}

export function classifyApiError(error: unknown): ApiFailure {
  const status = error instanceof HttpErrorResponse ? error.status : 0;
  const problem = error instanceof HttpErrorResponse && error.error && typeof error.error === 'object'
    ? error.error as ProblemDetails
    : {};
  const detail = typeof problem.detail === 'string' ? problem.detail : null;
  const title = typeof problem.title === 'string' ? problem.title : '';
  const kind: ApiFailureKind = status === 401 ? 'unauthorized'
    : status === 403 ? 'forbidden'
      : status === 404 ? 'not-found'
        : status === 409 ? 'conflict'
          : status === 400 || status === 422 ? 'validation'
            : status === 0 || status >= 500 ? 'unavailable' : 'unexpected';
  const safeMessage = kind === 'unauthorized' ? 'Your session is no longer available. Sign in again to continue.'
    : kind === 'forbidden' ? 'You do not have permission to view this supplier information.'
      : kind === 'not-found' ? 'The requested supplier record was not found.'
        : kind === 'conflict' ? (detail ?? 'The record changed. Reload it before trying again.')
          : kind === 'validation' ? (detail ?? 'The request could not be completed. Check the supplied values.')
            : kind === 'unavailable' ? 'Supplier information is temporarily unavailable. Try again.'
              : 'The request could not be completed. Try again.';
  const optimisticVersionConflict = kind === 'conflict'
    && /(?:expected version|version (?:has )?changed|record changed|supplier changed|reload and retry)/i.test(detail ?? '');
  return {
    kind,
    status,
    title: title || (kind === 'unavailable' ? 'Service unavailable' : 'Request failed'),
    message: safeMessage,
    detail,
    optimisticVersionConflict,
  };
}

export function isOptimisticVersionConflict(error: unknown): boolean {
  return classifyApiError(error).optimisticVersionConflict;
}
