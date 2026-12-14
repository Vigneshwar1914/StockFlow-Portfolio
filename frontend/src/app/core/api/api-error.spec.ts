import { HttpErrorResponse } from '@angular/common/http';
import { classifyApiError, isOptimisticVersionConflict } from './api-error';

describe('shared API error handling', () => {
  it('classifies forbidden and not-found Problem Details for screen states', () => {
    expect(classifyApiError(new HttpErrorResponse({ status: 403, error: { title: 'Forbidden', detail: 'Access is denied.' } })).kind).toBe('forbidden');
    expect(classifyApiError(new HttpErrorResponse({ status: 404, error: { title: 'Not Found', detail: 'Supplier not found.' } })).kind).toBe('not-found');
  });

  it('distinguishes an optimistic version conflict from other conflicts', () => {
    const stale = new HttpErrorResponse({ status: 409, error: { title: 'Conflict', detail: 'Supplier changed; reload and retry.' } });
    const duplicate = new HttpErrorResponse({ status: 409, error: { title: 'Conflict', detail: 'A duplicate record exists.' } });
    expect(classifyApiError(stale).kind).toBe('conflict');
    expect(isOptimisticVersionConflict(stale)).toBe(true);
    expect(isOptimisticVersionConflict(duplicate)).toBe(false);
  });

  it('maps service failures and unexpected errors to safe display messages', () => {
    expect(classifyApiError(new HttpErrorResponse({ status: 0 })).kind).toBe('unavailable');
    expect(classifyApiError(new Error('private')).message).not.toContain('private');
  });
});
