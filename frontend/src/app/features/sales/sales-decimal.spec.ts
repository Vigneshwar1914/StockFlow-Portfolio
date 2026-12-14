import { quantityWithinLimit, salesLinePreview } from './sales-decimal';

describe('sales decimal previews', () => {
  it('calculates price, discount and GST with exact decimal arithmetic and backend rounding order', () => {
    expect(salesLinePreview('2', '10.25', '1', '10', '18')).toEqual({
      net: '18.45',
      tax: '3.32',
      total: '21.77',
    });
    expect(salesLinePreview('1', '0.05', '1', '0', '10')).toEqual({
      net: '0.05',
      tax: '0.01',
      total: '0.06',
    });
  });
  it('compares dispatch quantities without floating-point rounding', () => {
    expect(quantityWithinLimit('1.000001', '1.000002')).toBe(true);
    expect(quantityWithinLimit('1.000003', '1.000002')).toBe(false);
    expect(quantityWithinLimit('0', '1')).toBe(false);
    expect(quantityWithinLimit('1.0000001', '1')).toBe(false);
  });
});
