export interface ReceiptQuantityInput { delivered: string; accepted: string; damaged: string; rejected: string; outstanding: string }

/** Matches the backend rule: delivered is classified into three buckets; accepted + damaged fulfill the PO. */
export function receiptQuantitiesValid(value: ReceiptQuantityInput): boolean {
  const delivered = units(value.delivered);
  const accepted = units(value.accepted);
  const damaged = units(value.damaged);
  const rejected = units(value.rejected);
  const outstanding = units(value.outstanding);
  return delivered !== null && accepted !== null && damaged !== null && rejected !== null && outstanding !== null
    && delivered > 0n && delivered === accepted + damaged + rejected && accepted + damaged <= outstanding;
}

function units(value: string): bigint | null {
  if (!/^\d+(\.\d{1,6})?$/.test(value)) return null;
  const [whole, fraction = ''] = value.split('.');
  return BigInt(whole) * 1_000_000n + BigInt((fraction + '000000').slice(0, 6));
}
