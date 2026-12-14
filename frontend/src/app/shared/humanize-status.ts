export function humanizeStatus(value: string | null | undefined): string {
  const label = value?.trim().replaceAll('_', ' ').toLowerCase();
  return label ? label[0].toUpperCase() + label.slice(1) : '—';
}
