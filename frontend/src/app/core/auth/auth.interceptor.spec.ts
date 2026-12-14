import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { AuthService } from './auth.service';
import { AUTH_RETRIED, authInterceptor } from './auth.interceptor';
import { ToastService } from '../ui/toast.service';

describe('authInterceptor', () => {
  let http: HttpTestingController;
  let auth: AuthService;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([authInterceptor])),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: ToastService, useValue: { show: vi.fn() } },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    auth = TestBed.inject(AuthService);
  });

  afterEach(() => http.verify());

  it('rotates the refresh cookie once after 401 and retries with the new in-memory bearer token', async () => {
    auth.accessToken.set('expired-synthetic-token');
    const result = new Promise((resolve, reject) => TestBed.inject(HttpClient).get('/api/dashboard').subscribe({ next: resolve, error: reject }));

    const first = http.expectOne('/api/dashboard');
    expect(first.request.headers.get('Authorization')).toBe('Bearer expired-synthetic-token');
    expect(first.request.headers.get('API-Version')).toBe('1.0');
    first.flush({ status: 401, title: 'Unauthorized' }, { status: 401, statusText: 'Unauthorized' });

    http.expectOne('/api/auth/csrf').flush({ headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf' });
    const refresh = http.expectOne('/api/auth/refresh');
    expect(refresh.request.headers.has('Authorization')).toBe(false);
    expect(refresh.request.withCredentials).toBe(true);
    refresh.flush({ accessToken: 'fresh-synthetic-token', tokenType: 'Bearer', expiresIn: 600 });

    const retry = http.expectOne('/api/dashboard');
    expect(retry.request.headers.get('Authorization')).toBe('Bearer fresh-synthetic-token');
    expect(retry.request.context.get(AUTH_RETRIED)).toBe(true);
    retry.flush({ activeProducts: 0 });
    expect(await result).toEqual({ activeProducts: 0 });
  });
});
