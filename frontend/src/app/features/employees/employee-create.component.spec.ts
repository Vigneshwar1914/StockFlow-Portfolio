import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { EmployeeCreateComponent } from './employee-create.component';

const csrf={headerName:'X-XSRF-TOKEN',token:'csrf-create'};
const created={id:'employee-2',employeeCode:'SF-220',email:'new@example.test',firstName:'New',lastName:null,phone:null,designation:null,lifecycleStatus:'PENDING_ACTIVATION',accountLocked:false};

describe('EmployeeCreateComponent',()=>{
  let http:HttpTestingController;let fixture:any;
  beforeEach(async()=>{
    TestBed.resetTestingModule();
    await TestBed.configureTestingModule({imports:[EmployeeCreateComponent],providers:[provideRouter([]),provideHttpClient(),provideHttpClientTesting()]}).compileComponents();
    http=TestBed.inject(HttpTestingController);fixture=TestBed.createComponent(EmployeeCreateComponent);fixture.detectChanges();
  });
  afterEach(()=>{http.verify();TestBed.resetTestingModule();});

  it('reviews account details before creating, then requests activation separately',()=>{
    http.expectOne('/api/warehouses?page=0&size=100').flush({content:[],page:0,size:100,totalElements:0});
    const component=fixture.componentInstance;
    component.form.setValue({employeeCode:'sf-220',email:'new@example.test',firstName:'New',lastName:'',phone:'',designation:''});
    component.reviewCreation();expect(component.showReview()).toBe(true);http.expectNone('/api/employees');
    component.confirmCreate();http.expectOne('/api/auth/csrf').flush(csrf);
    const request=http.expectOne('/api/employees');expect(request.request.method).toBe('POST');expect(request.request.body.employeeCode).toBe('SF-220');expect(request.request.body).not.toHaveProperty('password');
    request.flush(created,{status:201,statusText:'Created'});expect(component.created()?.lifecycleStatus).toBe('PENDING_ACTIVATION');expect(component.notice()).toContain('pending activation');
    component.openInvitationReview();expect(component.showInvitationReview()).toBe(true);component.requestInvitation();http.expectOne('/api/auth/csrf').flush(csrf);
    const invite=http.expectOne('/api/employees/employee-2/activation-requests');expect(invite.request.method).toBe('POST');invite.flush(null,{status:202,statusText:'Accepted'});
    http.expectOne('/api/employees/employee-2').flush(created);expect(component.invitationRequested()).toBe(true);expect(component.notice()).toContain('Email delivery is not confirmed');
  });

  it('uses exact email lookup after an uncertain create result without creating again',()=>{
    http.expectOne('/api/warehouses?page=0&size=100').flush({content:[],page:0,size:100,totalElements:0});
    const component=fixture.componentInstance;component.form.setValue({employeeCode:'SF-220',email:'new@example.test',firstName:'New',lastName:'',phone:'',designation:''});component.reviewCreation();component.confirmCreate();
    http.expectOne('/api/auth/csrf').flush(csrf);http.expectOne('/api/employees').error(new ProgressEvent('error'));
    expect(component.uncertain()).toBe(true);component.checkAccount();
    const lookup=http.expectOne((request)=>request.url==='/api/employees'&&request.params.get('search')==='new@example.test');expect(lookup.request.method).toBe('GET');lookup.flush({items:[created],page:0,size:25,total:1});
    expect(component.created()).toBeNull();expect(component.existingMatch()?.id).toBe('employee-2');expect(component.notice()).toContain('An exact email match exists');http.expectNone((request)=>request.method==='POST'&&request.url==='/api/employees');
  });
});
