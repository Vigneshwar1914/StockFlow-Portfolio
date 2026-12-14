const SCALE = 1_000_000n;

function scaled(value: string): bigint {
  const input = value.trim();
  const match = /^(-?)(\d+)(?:\.(\d+))?$/.exec(input);
  if (!match) throw new Error('Invalid quantity.');
  const fraction = match[3] ?? '';
  if (fraction.replace(/0+$/, '').length > 6)
    throw new Error('Quantity precision exceeds six decimal places.');
  const magnitude = BigInt(match[2]) * SCALE + BigInt((fraction + '000000').slice(0, 6));
  return match[1] ? -magnitude : magnitude;
}

function format(value: bigint): string {
  const negative = value < 0n;
  const magnitude = negative ? -value : value;
  const whole = (magnitude / SCALE).toString();
  const fraction = (magnitude % SCALE).toString().padStart(6, '0').replace(/0+$/, '');
  return `${negative ? '-' : ''}${whole}${fraction ? `.${fraction}` : ''}`;
}

export function addQuantity(left: string, right: string): string {
  return format(scaled(left) + scaled(right));
}

export function subtractQuantity(left: string, right: string): string {
  return format(scaled(left) - scaled(right));
}

export function compareQuantity(left: string, right: string): number {
  const a = scaled(left);
  const b = scaled(right);
  return a < b ? -1 : a > b ? 1 : 0;
}

export function validQuantityPrecision(value: string, maximumFractionalDigits: number): boolean {
  try {
    scaled(value);
    const fraction = value.trim().split('.')[1] ?? '';
    return fraction.replace(/0+$/, '').length <= maximumFractionalDigits;
  } catch {
    return false;
  }
}

export function validStockAmount(value: string): boolean {
  const match = /^(\d+)(?:\.(\d{1,6}))?$/.exec(value.trim());
  if (!match) return false;
  const significantWholeDigits = match[1].replace(/^0+/, '').length;
  return significantWholeDigits <= 13;
}
