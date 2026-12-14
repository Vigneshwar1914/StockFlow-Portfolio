function scaled(value: string, scale = 6): bigint {
  const normalized = value.trim();
  if (!/^-?\d+(?:\.\d+)?$/.test(normalized)) throw new Error('Invalid decimal');
  const negative = normalized.startsWith('-');
  const [whole, fraction = ''] = normalized.replace('-', '').split('.');
  const result =
    BigInt(whole) * 10n ** BigInt(scale) +
    BigInt((fraction + '0'.repeat(scale)).slice(0, scale) || '0');
  return negative ? -result : result;
}

function roundedDivision(numerator: bigint, denominator: bigint): bigint {
  if (denominator === 0n) throw new Error('Division by zero');
  const negative = numerator < 0n !== denominator < 0n;
  const n = numerator < 0n ? -numerator : numerator;
  const d = denominator < 0n ? -denominator : denominator;
  const q = n / d;
  const rounded = q + ((n % d) * 2n >= d ? 1n : 0n);
  return negative ? -rounded : rounded;
}

function cents(value: bigint): string {
  const negative = value < 0n;
  const abs = negative ? -value : value;
  return `${negative ? '-' : ''}${abs / 100n}.${(abs % 100n).toString().padStart(2, '0')}`;
}

export function salesLinePreview(
  quantity: string,
  unitPrice: string,
  conversionFactor: string,
  discountPercent: string,
  gstRate: string,
): { net: string; tax: string; total: string } {
  const scale = 6;
  const base = (scaled(quantity, scale) * scaled(conversionFactor, scale)) / 10n ** BigInt(scale);
  const grossScaled = (base * scaled(unitPrice, scale)) / 10n ** BigInt(scale);
  const net = roundedDivision(
    grossScaled * (100n * 10n ** BigInt(scale) - scaled(discountPercent, scale)),
    100n * 10n ** BigInt(scale + 4),
  );
  const tax = roundedDivision(net * scaled(gstRate, scale), 100n * 10n ** BigInt(scale));
  return { net: cents(net), tax: cents(tax), total: cents(net + tax) };
}

export function quantityWithinLimit(quantity: string, limit: string): boolean {
  try {
    if (!/^\d+(?:\.\d{1,6})?$/.test(quantity)) return false;
    const value = scaled(quantity);
    return value > 0n && value <= scaled(limit);
  } catch {
    return false;
  }
}
