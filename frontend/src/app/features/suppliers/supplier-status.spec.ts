import { SUPPLIER_STATUSES, supplierStatusLabel } from './supplier-status';

describe('supplier lifecycle display', () => {
  it('supports exactly the five authoritative backend lifecycle states', () => {
    expect(SUPPLIER_STATUSES).toEqual(['DRAFT', 'PENDING_APPROVAL', 'ACTIVE', 'SUSPENDED', 'ARCHIVED']);
    expect(SUPPLIER_STATUSES.map(supplierStatusLabel)).toEqual(['Draft', 'Pending approval', 'Active', 'Suspended', 'Archived']);
  });
});
