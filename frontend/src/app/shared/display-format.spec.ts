import { formatKpiMoney, formatMoney, formatQuantity, formatPercent, formatUnitCost } from './display-format';
import { humanizeStatus } from './humanize-status';

describe('business display values', () => {
  it('uses whole rupees for the KPI only', () => {
    expect(formatKpiMoney('250330.000000')).toBe('INR 2,50,330');
    expect(formatKpiMoney(999.5)).toBe('INR 1,000');
    expect(formatMoney(999.5)).toBe('INR 999.50');
    expect(formatUnitCost('-0.000001')).toBe('INR -0.000001');
  });

  it('groups rupees and rounds only for display', () => {
    expect(formatMoney('56050.000000')).toBe('INR 56,050.00');
    expect(formatMoney(9500)).toBe('INR 9,500.00');
    expect(formatMoney('250330.000000')).toBe('INR 2,50,330.00');
    expect(formatMoney('-999.995')).toBe('INR -1,000.00');
    expect(formatMoney(0)).toBe('INR 0.00');
    expect(formatMoney('9999999999999999.99')).toBe('INR 9,99,99,99,99,99,99,999.99');
  });

  it('preserves meaningful digits in quantities, rates and unit costs', () => {
    expect(formatQuantity('16.000000')).toBe('16');
    expect(formatQuantity(2.125)).toBe('2.125');
    expect(formatQuantity('1.500000')).toBe('1.5');
    expect(formatQuantity('-0.000001')).toBe('-0.000001');
    expect(formatQuantity(1e-7)).toBe('0.0000001');
    expect(formatQuantity('0.000')).toBe('0');
    expect(formatPercent('18.0000')).toBe('18%');
    expect(formatPercent(0)).toBe('0%');
    expect(formatUnitCost('7120.001200')).toBe('INR 7,120.0012');
  });

  it('keeps missing or withheld amounts distinct from zero', () => {
    for (const value of [null, undefined, '', '  ', NaN, Infinity, 'REDACTED']) {
      expect(formatKpiMoney(value)).toBe('—');
      expect(formatMoney(value)).toBe('—');
      expect(formatUnitCost(value)).toBe('—');
      expect(formatPercent(value)).toBe('—');
    }
  });

  it('labels technical values in sentence case', () => {
    expect(humanizeStatus('TAX_EXCLUSIVE')).toBe('Tax exclusive');
    expect(humanizeStatus('TAX_INCLUSIVE')).toBe('Tax inclusive');
    expect(humanizeStatus('PARTIALLY_RECEIVED')).toBe('Partially received');
  });
});
