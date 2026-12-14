import { signal } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';
import { EmployeeDetailsComponent } from './employee-details.component';

const employee={id:'target',employeeCode:'SF-220',email:'target@example.test',firstName:'Taylor',lastName:'Employee',phone:'555',designation:'Buyer',lifecycleStatus:'ACTIVE',accountLocked:false};
const csrf={headerName:'X-XSRF-TOKEN',token:'csrf-profile'};

describe('EmployeeDetailsComponent',()=>{
  let http:HttpTestingController;let fixture:any;
  beforeEach(async()=>{
    TestBed.resetTestingModule();
    await TestBed.configureTestingModule({imports:[EmployeeDetailsComponent],providers:[provideRouter([]),provideHttpClient(),provideHttpClientTesting(),{provide:ActivatedRoute,useValue:{snapshot:{paramMap:convertToParamMap({id:'target'})}}},{provide:AuthService,useValue:{currentEmployee:signal({id:'admin',employeeCode:'SF-1',email:'admin@example.test',firstName:'Admin',lastName:null,roles:[{role:'SUPER_ADMIN',warehouseId:null}]})}}]}).compileComponents();
    http=TestBed.inject(HttpTestingController);fixture=TestBed.createComponent(EmployeeDetailsComponent);fixture.detectChanges();
  });
  afterEach(()=>{http.verify();TestBed.resetTestingModule();});

  it('updates only editable profile fields and keeps email and employee code outside the form',()=>{
    http.expectOne('/api/employees/target').flush(employee);http.expectOne('/api/employees/target/assignment-history').flush([]);http.expectOne('/api/warehouses?page=0&size=100').flush({content:[],page:0,size:100,totalElements:0});
    const component=fixture.componentInstance;component.beginEdit();component.form.controls.firstName.setValue(' Taylor Revised ');component.form.controls.phone.setValue('');component.form.controls.designation.setValue('');component.form.markAsDirty();
    expect(Object.keys(component.form.controls)).not.toContain('email');expect(Object.keys(component.form.controls)).not.toContain('employeeCode');
    component.saveProfile();http.expectOne('/api/auth/csrf').flush(csrf);
    const request=http.expectOne('/api/employees/target/profile');expect(request.request.method).toBe('PUT');expect(request.request.headers.get('X-XSRF-TOKEN')).toBe('csrf-profile');
    expect(request.request.body).toEqual({firstName:'Taylor Revised',lastName:'Employee',phone:null,designation:null});
    request.flush({...employee,firstName:'Taylor Revised',phone:null,designation:null});expect(component.employee()?.email).toBe('target@example.test');expect(component.editing()).toBe(false);
  });

  it('explains session revocation in employee terms without developer-facing API text',()=>{
    http.expectOne('/api/employees/target').flush(employee);
    http.expectOne('/api/employees/target/assignment-history').flush([]);
    http.expectOne('/api/warehouses?page=0&size=100').flush({content:[],page:0,size:100,totalElements:0});
    const component=fixture.componentInstance;component.action.set('sessions');
    expect(component.actionExplanation()).toContain('signs the employee out on every device');
    expect(component.actionExplanation()).not.toContain('API');
  });
});
