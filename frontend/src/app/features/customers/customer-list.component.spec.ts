import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { CustomerApiService } from './customer-api.service';
import { CustomerListComponent } from './customer-list.component';

describe('Customer pagination', () => {
  it.each([0, 1, 25, 26])('respects the server total of %i', (totalElements) => {
    const list = vi.fn(({page, size}) => of({
      page, size, totalElements,
      content: Array.from({length: Math.min(size, totalElements - page * size)}, (_, id) =>
        ({id: String(id), status: 'ACTIVE', legalName: 'Customer ' + id})),
    }));
    TestBed.configureTestingModule({providers: [
      provideRouter([]),
      {provide: AuthService, useValue: {currentEmployee: () => null}},
      {provide: CustomerApiService, useValue: {list}},
    ]});
    const fixture = TestBed.createComponent(CustomerListComponent);
    fixture.detectChanges();
    const buttons = fixture.nativeElement.querySelectorAll('.pagination button');
    if (!totalElements) {
      expect(buttons).toHaveLength(0);
      expect(fixture.nativeElement.textContent).toContain('No customers yet');
      return;
    }
    const [previous, next] = buttons;
    expect(previous.disabled).toBe(true);
    expect(next.disabled).toBe(totalElements <= 25);
    previous.click();
    next.click();
    fixture.detectChanges();
    if (totalElements > 25) {
      expect(list).toHaveBeenLastCalledWith(expect.objectContaining({page: 1, size: 25}));
      expect(next.disabled).toBe(true);
      expect(previous.disabled).toBe(false);
      next.click();
      previous.click();
      fixture.detectChanges();
      expect(list).toHaveBeenLastCalledWith(expect.objectContaining({page: 0}));
    }
    fixture.componentInstance.move(-1);
    expect(list).toHaveBeenCalledTimes(totalElements > 25 ? 3 : 1);
  });
});
