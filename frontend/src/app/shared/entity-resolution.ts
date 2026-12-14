import { Observable, catchError, defaultIfEmpty, defer, from, map, mergeMap, of, take, timeout } from 'rxjs';

export type EntityLookupFailure = 'missing' | 'restricted' | 'request-failed';

/** One terminal outcome for one requested entity ID. */
export type EntityResolution<T> =
  | { id: string; entity: T; failure?: never }
  | { id: string; entity?: never; failure: EntityLookupFailure };

const DEFAULT_CONCURRENCY = 6;
const DEFAULT_TIMEOUT_MS = 15_000;

/** Resolves unique IDs with bounded concurrency and emits each result as soon as that request settles. */
export function resolveEntities<T>(
  ids: readonly string[],
  fetch: (id: string) => Observable<T>,
  keyOf: (entity: T) => string,
  concurrency = DEFAULT_CONCURRENCY,
  timeoutMs = DEFAULT_TIMEOUT_MS,
): Observable<EntityResolution<T>> {
  const uniqueIds = [...new Set(ids.filter(Boolean))];
  return from(uniqueIds).pipe(
    mergeMap((id) => defer(() => fetch(id)).pipe(
      timeout({ first: Math.max(1, timeoutMs), each: Math.max(1, timeoutMs) }),
      take(1),
      map((entity): EntityResolution<T> => keyOf(entity) === id
        ? { id, entity }
        : { id, failure: 'request-failed' }),
      defaultIfEmpty({ id, failure: 'request-failed' } as EntityResolution<T>),
      catchError((error: unknown) => of({ id, failure: failureKind(error) } as EntityResolution<T>)),
    ), Math.max(1, concurrency)),
  );
}

function failureKind(error: unknown): EntityLookupFailure {
  const status = (error as { status?: unknown } | null)?.status;
  if (status === 404) return 'missing';
  if (status === 401 || status === 403) return 'restricted';
  return 'request-failed';
}
