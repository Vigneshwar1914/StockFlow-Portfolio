import { defer, delay, EMPTY, finalize, lastValueFrom, NEVER, Observable, of, Subject, throwError, toArray } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';
import { resolveEntities } from './entity-resolution';

interface Product { id: string; name: string; }

describe('resolveEntities', () => {
  it('publishes a successful product while another lookup is still pending', () => {
    const pending = new Map<string, Subject<Product>>();
    const completed: Array<{ id: string; entity?: Product; failure?: string }> = [];
    resolveEntities(['first', 'second'], id => {
      const subject = new Subject<Product>();
      pending.set(id, subject);
      return subject;
    }, product => product.id, 2).subscribe(result => completed.push(result as typeof completed[number]));

    pending.get('first')?.next({ id: 'first', name: 'First product' });
    pending.get('first')?.complete();

    expect(completed).toEqual([{ id: 'first', entity: { id: 'first', name: 'First product' } }]);
  });

  it('loads every distinct product while keeping concurrent requests bounded', async () => {
    let inFlight = 0;
    let maxInFlight = 0;
    const ids = Array.from({ length: 17 }, (_, index) => `product-${index}`);
    const results = await lastValueFrom(resolveEntities(ids, id => defer(() => {
      inFlight++;
      maxInFlight = Math.max(maxInFlight, inFlight);
      return of({ id, name: id }).pipe(delay(1), finalize(() => inFlight--));
    }), product => product.id, 6).pipe(toArray()));

    expect(maxInFlight).toBe(6);
    expect(results).toHaveLength(17);
    expect(results.map(result => result.id).sort()).toEqual(ids.sort());
  });

  it('requests duplicate product IDs once and returns each result under its requested ID', async () => {
    const fetch = vi.fn((id: string) => of({ id, name: id }));
    const results = await lastValueFrom(resolveEntities(
      ['same', 'same', 'other'], fetch, product => product.id,
    ).pipe(toArray()));

    expect(fetch).toHaveBeenCalledTimes(2);
    expect(results.map(result => result.id).sort()).toEqual(['other', 'same']);
  });

  it('continues queued lookups after a failed product request', async () => {
    const fetch = vi.fn((id: string) => id === 'failed'
      ? throwError(() => ({ status: 503 }))
      : of({ id, name: id }));
    const results = await lastValueFrom(resolveEntities(
      ['failed', 'second', 'third', 'fourth', 'fifth'], fetch, product => product.id, 2,
    ).pipe(toArray()));

    expect(fetch).toHaveBeenCalledTimes(5);
    expect(results.find(result => result.id === 'failed')).toMatchObject({ id: 'failed', failure: 'request-failed' });
    expect(results.filter(result => result.entity).map(result => result.id).sort())
      .toEqual(['fifth', 'fourth', 'second', 'third']);
  });

  it('turns empty, synchronous and timed-out lookups into terminal failures', async () => {
    const fetch = (id: string): Observable<Product> => {
      if (id === 'empty') return EMPTY as Observable<Product>;
      if (id === 'throws') throw new Error('lookup construction failed');
      return NEVER as Observable<Product>;
    };
    const results = await lastValueFrom(resolveEntities(
      ['empty', 'throws', 'pending'], fetch, product => product.id, 2, 20,
    ).pipe(toArray()));

    expect(results.map(result => [result.id, result.failure]).sort()).toEqual([
      ['empty', 'request-failed'],
      ['pending', 'request-failed'],
      ['throws', 'request-failed'],
    ]);
  });

  it('classifies missing and restricted responses without stopping the rest of the queue', async () => {
    const fetch = (id: string): Observable<Product> => id === 'missing'
      ? throwError(() => ({ status: 404 }))
      : id === 'restricted'
        ? throwError(() => ({ status: 403 }))
        : of({ id, name: 'Healthy product' });
    const results = await lastValueFrom(resolveEntities(
      ['missing', 'restricted', 'healthy'], fetch,
      product => product.id,
      2,
    ).pipe(toArray()));

    expect(results.find(result => result.id === 'missing')?.failure).toBe('missing');
    expect(results.find(result => result.id === 'restricted')?.failure).toBe('restricted');
    expect(results.find(result => result.id === 'healthy')?.entity?.name).toBe('Healthy product');
  });

  it('does not associate a mismatched response ID with the requested product', async () => {
    const results = await lastValueFrom(resolveEntities(
      ['requested'], () => of({ id: 'different', name: 'Wrong product' }), product => product.id,
    ).pipe(toArray()));

    expect(results).toEqual([{ id: 'requested', failure: 'request-failed' }]);
  });
});
