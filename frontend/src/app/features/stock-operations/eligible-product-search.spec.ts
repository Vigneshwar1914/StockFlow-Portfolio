import { filterEligibleProducts } from './eligible-product-search';

describe('filterEligibleProducts', () => {
  it('searches within the existing eligible set without adding ineligible products', () => {
    const eligible = [{ sku: 'USB-C-DOCK', name: 'USB-C docking station' }, { sku: 'SW-24P', name: '24-port switch' }];
    const searchableText = (item: typeof eligible[number]) => `${item.name} ${item.sku}`;
    expect(filterEligibleProducts(eligible, 'switch', searchableText)).toEqual([eligible[1]]);
    expect(filterEligibleProducts(eligible, '  ', searchableText)).toEqual(eligible);
  });
});
