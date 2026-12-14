import { TestBed } from '@angular/core/testing';
import { ActivatedRoute } from '@angular/router';
import { ActionDialogs } from '../../shared/action-dialog';
import { SupplierApiService } from './supplier-api.service';
import { SupplierFormComponent } from './supplier-form.component';

describe('SupplierFormComponent unsaved changes', () => {
  it('asks before leaving a dirty form and allows leaving a pristine form', async () => {
    const discard = vi.fn().mockResolvedValue(false);
    await TestBed.configureTestingModule({
      imports: [SupplierFormComponent],
      providers: [
        { provide: ActionDialogs, useValue: { discard } },
        { provide: SupplierApiService, useValue: {} },
        { provide: ActivatedRoute, useValue: { snapshot: { paramMap: { get: () => null } } } },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(SupplierFormComponent);
    expect(fixture.componentInstance.canDeactivate()).toBe(true);
    fixture.componentInstance.form.controls.legalName.setValue('Unsaved synthetic supplier');
    fixture.componentInstance.form.markAsDirty();
    expect(await fixture.componentInstance.canDeactivate()).toBe(false);
    expect(discard).toHaveBeenCalledWith('Discard unsaved supplier changes?');
  });
});
