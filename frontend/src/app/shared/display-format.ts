import { humanizeStatus } from './humanize-status';

type DecimalValue = number | string | null | undefined;

const quantity = new Intl.NumberFormat('en-IN', { maximumFractionDigits: 20 });
const rupees = new Intl.NumberFormat('en-IN', {
  minimumFractionDigits: 2, maximumFractionDigits: 2,
});

const wholeRupees = new Intl.NumberFormat('en-IN', { maximumFractionDigits: 0 });

function decimal(value: DecimalValue): string | undefined {
  const raw = value?.toString().trim();
  return raw && /^-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?$/.test(raw) && Number.isFinite(Number(raw))
    ? raw : undefined;
}

// Intl accepts decimal strings directly. Keep the original digits for large amounts.
function formatInr(value: DecimalValue, formatter: Intl.NumberFormat): string {
  const raw = decimal(value);
  return raw ? 'INR ' + formatter.format(raw as unknown as number) : '—';
}

export function formatKpiMoney(value: DecimalValue): string {
  return formatInr(value, wholeRupees);
}

export function formatMoney(value: DecimalValue, currency?: string | null): string {
  if (!currency || currency === 'INR') return formatInr(value, rupees);
  const raw = decimal(value);
  if (!raw) return '—';
  if (!/^[A-Z]{3}$/.test(currency)) return '—';
  return new Intl.NumberFormat('en-IN', {
    style: 'currency', currency, minimumFractionDigits: 2, maximumFractionDigits: 2,
  }).format(raw as unknown as number);
}

export function formatQuantity(value: DecimalValue): string {
  const raw = decimal(value);
  return raw ? quantity.format(raw as unknown as number) : '—';
}

export function formatUnitCost(value: DecimalValue): string {
  return formatInr(value, quantity);
}

export function formatPercent(value: DecimalValue): string {
  const amount = formatQuantity(value);
  return amount === '—' ? amount : amount + '%';
}

export function formatAlertDetail(alert: { type: string; detail: string }): string {
  return alert.type === 'LOW_STOCK' || alert.type === 'OUT_OF_STOCK'
    ? formatQuantity(alert.detail) : humanizeStatus(alert.detail);
}
