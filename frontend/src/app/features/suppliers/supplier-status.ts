import { SupplierLifecycleStatus, SUPPLIER_STATUSES } from './supplier.models';

export { SUPPLIER_STATUSES };

const LABELS: Record<SupplierLifecycleStatus, string> = {
  DRAFT: 'Draft',
  PENDING_APPROVAL: 'Pending approval',
  ACTIVE: 'Active',
  SUSPENDED: 'Suspended',
  ARCHIVED: 'Archived',
};

export function supplierStatusLabel(status: SupplierLifecycleStatus): string {
  return LABELS[status];
}

export function supplierStatusClass(status: SupplierLifecycleStatus): string {
  return `status-${status.toLowerCase().replaceAll('_', '-')}`;
}
