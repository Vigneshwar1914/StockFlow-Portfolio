import { CanDeactivateFn } from '@angular/router';
import { WarehousePageComponent } from './warehouse-page.component';
export const warehouseUnsavedGuard: CanDeactivateFn<WarehousePageComponent> = component => component.canDeactivate();
