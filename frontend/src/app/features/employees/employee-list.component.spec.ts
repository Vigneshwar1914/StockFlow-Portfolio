import { signal } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';
import { CurrentEmployee } from '../../core/auth/auth.models';
import { EmployeeListComponent } from './employee-list.component';

const current:CurrentEmployee={id:'self',employeeCode:'SF-1',email:'admin@example.test',firstName:'Admin',lastName:null,roles:[{role:'SUPER_ADMIN',warehouseId:null}]};
const row=(id:string,overrides:Partial<{lifecycleStatus:'PENDING_ACTIVATION'|'ACTIVE'|'DEACTIVATED';accountLocked:boolean}>={})=>({id,employeeCode:`SF-${id}`,email:`${id}@example.test`,firstName:id,lastName:null,phone:null,designation:null,lifecycleStatus:overrides.lifecycleStatus??'ACTIVE',accountLocked:overrides.accountLocked??false});

describe('EmployeeListComponent',()=>{
  let http:HttpTestingController;
  async function create(){
    TestBed.resetTestingModule();
    await TestBed.configureTestingModule({imports:[EmployeeListComponent],providers:[provideRouter([]),provideHttpClient(),provideHttpClientTesting(),{provide:AuthService,useValue:{currentEmployee:signal(current)}}]}).compileComponents();
    http=TestBed.inject(HttpTestingController);const fixture=TestBed.createComponent(EmployeeListComponent);fixture.detectChanges();return fixture;
  }
  afterEach(()=>{http?.verify();TestBed.resetTestingModule();});

  it('keeps administrative, activation and lockout state independent and hides self mutations',async()=>{
    const fixture=await create();
    const employees=http.expectOne((candidate)=>candidate.url==='/api/employees');employees.flush({items:[row('self',{lifecycleStatus:'PENDING_ACTIVATION',accountLocked:true}),row('other',{lifecycleStatus:'DEACTIVATED',accountLocked:true})],page:0,size:25,total:2});
    http.expectOne('/api/warehouses?page=0&size=100').flush({content:[],page:0,size:100,totalElements:0});fixture.detectChanges();
    const component=fixture.componentInstance;
    expect(component.adminLabel(component.records()[0])).toBe('Active');
    expect(component.activationLabel(component.records()[0])).toBe('Pending activation');
    expect(component.records()[0].accountLocked).toBe(true);
    expect(component.adminLabel(component.records()[1])).toBe('Deactivated');
    expect(component.canMutate(component.records()[0])).toBe(false);
    expect(component.canMutate(component.records()[1])).toBe(true);
    expect(fixture.nativeElement.textContent).toContain('Security lock status is shown for the current page');
  });

  it('keeps lockout filtering page-local and never sends an unsupported lock parameter',async()=>{
    const fixture=await create();
    http.expectOne((candidate)=>candidate.url==='/api/employees').flush({items:[row('one',{accountLocked:true}),row('two')],page:0,size:25,total:42});
    http.expectOne('/api/warehouses?page=0&size=100').flush({content:[],page:0,size:100,totalElements:0});fixture.detectChanges();
    fixture.componentInstance.lifecycle.set('LOCKED');fixture.componentInstance.load();
    const request=http.expectOne((candidate)=>candidate.url==='/api/employees');expect(request.request.params.has('lifecycle')).toBe(false);expect(request.request.params.has('locked')).toBe(false);
    request.flush({items:[row('three',{accountLocked:true}),row('four')],page:0,size:25,total:42});fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('1 locked on this page');
    expect(fixture.nativeElement.textContent).toContain('server returned 42 records');
  });

  it('describes activation and session actions without developer-facing API limitations',async()=>{
    const fixture=await create();
    http.expectOne((candidate)=>candidate.url==='/api/employees').flush({items:[row('other',{lifecycleStatus:'PENDING_ACTIVATION'})],page:0,size:25,total:1});
    http.expectOne('/api/warehouses?page=0&size=100').flush({content:[],page:0,size:100,totalElements:0});
    const component=fixture.componentInstance;
    component.action.set('resend');
    expect(component.actionDescription()).toContain('An activation request will be issued');
    expect(component.actionDescription()).not.toContain('backend');
    component.action.set('revoke-sessions');
    expect(component.actionDescription()).toContain('signs the employee out on every device');
    expect(component.actionDescription()).not.toContain('API');
  });
});
