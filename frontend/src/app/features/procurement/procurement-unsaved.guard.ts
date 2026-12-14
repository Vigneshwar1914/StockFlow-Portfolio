import { CanDeactivateFn } from '@angular/router';
import { ProcurementPageComponent } from './procurement-page.component';

export const procurementUnsavedGuard: CanDeactivateFn<ProcurementPageComponent> = component => component.canDeactivate();
