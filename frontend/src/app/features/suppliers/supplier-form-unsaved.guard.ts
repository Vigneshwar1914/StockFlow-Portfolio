import { CanDeactivateFn } from '@angular/router';
import { SupplierFormComponent } from './supplier-form.component';

export const supplierFormUnsavedGuard: CanDeactivateFn<SupplierFormComponent> = component => component.canDeactivate();
