import { canOpenModule, navigationForRoles } from './navigation-access';

describe('navigationForRoles', () => {
  it('shows only modules available to the current backend role grants', () => {
    const inventory = navigationForRoles(['INVENTORY_MANAGER', 'WAREHOUSE_STAFF']);
    const labels = inventory.flatMap((group) => group.items.map((item) => item.label));

    expect(labels).toContain('Inventory');
    expect(labels).toContain('Purchase orders');
    expect(labels).not.toContain('Employees');
    expect(labels).not.toContain('Customers');
  });

  it('limits audit history to Super Admin while exposing personal settings to active employees', () => {
    const labels = navigationForRoles(['AUDITOR']).flatMap((group) => group.items.map((item) => item.label));
    expect(labels).not.toContain('Audit history');
    expect(labels).not.toContain('Employees');
    expect(labels).toContain('Settings');
    expect(navigationForRoles(['SUPER_ADMIN']).flatMap((group) => group.items.map((item) => item.label))).toContain('Audit history');
  });

  it('keeps organization-wide catalog navigation available to sales roles with active accounts', () => {
    const labels = navigationForRoles(['SALES_MANAGER']).flatMap((group) => group.items.map((item) => item.label));
    expect(labels).toContain('Products');
    expect(labels).toContain('Categories');
  });

  it('blocks direct navigation to modules hidden from the current role', () => {
    expect(canOpenModule(['AUDITOR'], 'employees')).toBe(false);
    expect(canOpenModule(['SUPER_ADMIN'], 'employees')).toBe(true);
  });

  it('authorizes supplier navigation from global capabilities without role scopes', () => {
    expect(canOpenModule(['PROCUREMENT_MANAGER'], 'suppliers')).toBe(false);
    expect(canOpenModule(['PROCUREMENT_MANAGER'], 'suppliers', ['SUPPLIER_MANAGE'])).toBe(true);
    expect(canOpenModule([], 'suppliers', ['CATALOGUE_READ', 'COMMERCIAL_READ'])).toBe(true);
    expect(canOpenModule([], 'suppliers', ['COMMERCIAL_READ'])).toBe(false);
    expect(canOpenModule([], 'suppliers', ['PURCHASE_COST_READ'])).toBe(false);
    expect(canOpenModule(['PROCUREMENT_MANAGER'], 'suppliers', [])).toBe(false);
    expect(canOpenModule(['SUPER_ADMIN'], 'employees')).toBe(true);
  });

  it('shows supplier navigation to an Auditor using its global capability snapshot', () => {
    const groups = navigationForRoles([], ['CATALOGUE_READ', 'COMMERCIAL_READ']);
    expect(groups.flatMap((group) => group.items.map((item) => item.label))).toContain('Suppliers');
    expect(navigationForRoles([], ['COMMERCIAL_READ']).flatMap((group) => group.items.map((item) => item.label))).not.toContain('Suppliers');
  });
});
