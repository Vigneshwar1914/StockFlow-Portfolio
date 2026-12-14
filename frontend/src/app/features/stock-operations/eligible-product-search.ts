export function filterEligibleProducts<T>(
  eligible: readonly T[],
  query: string,
  searchableText: (item: T) => string,
): T[] {
  const normalized = query.trim().toLocaleLowerCase();
  return normalized ? eligible.filter(item => searchableText(item).toLocaleLowerCase().includes(normalized)) : [...eligible];
}
