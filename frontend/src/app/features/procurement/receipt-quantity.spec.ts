import { receiptQuantitiesValid } from './receipt-quantity';

describe('receiptQuantitiesValid', () => {
  it('uses exact decimal arithmetic and counts accepted plus damaged toward remaining quantity', () => {
    expect(receiptQuantitiesValid({ delivered: '1.000001', accepted: '0.500001', damaged: '0.5', rejected: '0', outstanding: '1.000001' })).toBe(true);
  });

  it('rejects a mismatched delivery breakdown and over-receipt', () => {
    expect(receiptQuantitiesValid({ delivered: '2', accepted: '1', damaged: '0', rejected: '0', outstanding: '2' })).toBe(false);
    expect(receiptQuantitiesValid({ delivered: '2', accepted: '1.5', damaged: '0.5', rejected: '0', outstanding: '1.999999' })).toBe(false);
  });
});
