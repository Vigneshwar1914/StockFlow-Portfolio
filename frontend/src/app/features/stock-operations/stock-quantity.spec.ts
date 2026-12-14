import {
  addQuantity,
  compareQuantity,
  subtractQuantity,
  validQuantityPrecision,
  validStockAmount,
} from './stock-quantity';

describe('stock quantity arithmetic', () => {
  it('adds and subtracts six-decimal quantities without binary floating-point drift', () => {
    expect(subtractQuantity('0.1', '0.000001')).toBe('0.099999');
    expect(addQuantity('9999999999999.999999', '0.000001')).toBe('10000000000000');
  });

  it('compares exact quantities and honors each unit precision', () => {
    expect(compareQuantity('1.000001', '1.000002')).toBeLessThan(0);
    expect(validQuantityPrecision('2.50', 1)).toBe(true);
    expect(validQuantityPrecision('2.501', 2)).toBe(false);
    expect(validQuantityPrecision('0', 3)).toBe(true);
  });

  it('matches the opening-stock DECIMAL(19,6) amount bounds', () => {
    expect(validStockAmount('9999999999999.123456')).toBe(true);
    expect(validStockAmount('0')).toBe(true);
    expect(validStockAmount('10000000000000')).toBe(false);
    expect(validStockAmount('1.1234567')).toBe(false);
    expect(validStockAmount('-1')).toBe(false);
    expect(validStockAmount('1,000')).toBe(false);
  });
});
