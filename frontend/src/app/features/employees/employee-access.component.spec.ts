import { signal } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';
import { EmployeeAccessComponent } from './employee-access.component';

const record={id:'target',employeeCode:'SF-220',email:'target@example.test',firstName:'Taylor',lastName:'Employee',phone:null,designation:null,lifecycleStatus:'ACTIVE',accountLocked:false};
const csrf={headerName:'X-XSRF-TOKEN',token:'csrf-test'};

describe('EmployeeAccessComponent',()=>{
  let http:HttpTestingController;let fixture:any;
  beforeEach(async()=>{
    TestBed.resetTestingModule();
    await TestBed.configureTestingModule({imports:[EmployeeAccessComponent],providers:[provideRouter([]),provideHttpClient(),provideHttpClientTesting(),{provide:ActivatedRoute,useValue:{snapshot:{paramMap:convertToParamMap({id:'target'})}}},{provide:AuthService,useValue:{currentEmployee:signal({id:'admin',employeeCode:'SF-1',email:'admin@example.test',firstName:'Admin',lastName:null,roles:[{role:'SUPER_ADMIN',warehouseId:null}]})}}]}).compileComponents();
    http=TestBed.inject(HttpTestingController);fixture=TestBed.createComponent(EmployeeAccessComponent);fixture.detectChanges();
  });
  afterEach(()=>{http.verify();TestBed.resetTestingModule();});

  it('keeps proposals separate until review and grants warehouse scope before its role',()=>{
    http.expectOne('/api/employees/target').flush(record);
    http.expectOne('/api/employees/target/assignment-history').flush([]);
    http.expectOne('/api/warehouses?page=0&size=100').flush({content:[{id:'wh-1',warehouseCode:'WH-1',name:'North',lifecycleStatus:'ACTIVE'}],page:0,size:100,totalElements:1});
    const component=fixture.componentInstance;
    component.selectedWarehouse.set('wh-1');component.addWarehouse();
    expect(component.selectedRole()).toBe('');
    component.addRole();
    component.selectedRole.set('INVENTORY_MANAGER');component.selectedRoleWarehouse.set('wh-1');component.addRole();
    component.addRole();
    expect(component.drafts().filter((proposal:{kind:string})=>proposal.kind==='add-role')).toHaveLength(1);
    expect(component.drafts()).toHaveLength(2);expect(component.showReview()).toBe(false);
    http.expectNone('/api/employees/target/warehouse-assignments');
    component.openReview();expect(component.showReview()).toBe(true);
    component.confirmChanges();
    http.expectOne('/api/auth/csrf').flush(csrf);
    const warehouse=http.expectOne('/api/employees/target/warehouse-assignments');
    expect(warehouse.request.method).toBe('POST');expect(warehouse.request.body).toEqual({warehouseId:'wh-1'});warehouse.flush({id:'warehouse-assignment-1'},{status:201,statusText:'Created'});
    http.expectOne('/api/auth/csrf').flush(csrf);
    const role=http.expectOne('/api/employees/target/role-assignments');
    expect(role.request.method).toBe('POST');expect(role.request.body).toEqual({role:'INVENTORY_MANAGER',warehouseId:'wh-1'});role.flush({id:'role-assignment-1'},{status:201,statusText:'Created'});
    http.expectOne('/api/employees/target').flush(record);
    http.expectOne('/api/employees/target/assignment-history').flush([{id:'warehouse-assignment-1',role:null,warehouseId:'wh-1',assignedAt:'2026-01-01T00:00:00Z',revokedAt:null,assignedBy:'admin',revokedBy:null},{id:'role-assignment-1',role:'INVENTORY_MANAGER',warehouseId:'wh-1',assignedAt:'2026-01-01T00:00:01Z',revokedAt:null,assignedBy:'admin',revokedBy:null}]);
    fixture.detectChanges();expect(component.drafts()).toHaveLength(0);expect(component.currentAssignments()).toHaveLength(2);
  });

  it('requires recent reauthentication before reading global grants',()=>{
    http.expectOne('/api/employees/target').flush(record);http.expectOne('/api/employees/target/assignment-history').flush([]);http.expectOne('/api/warehouses?page=0&size=100').flush({content:[],page:0,size:100,totalElements:0});
    const component=fixture.componentInstance;expect(component.grantsUnlocked()).toBe(false);http.expectNone('/api/employees/target/global-grants');
    component.password.set('current-password');component.unlockGlobalHistory();
    http.expectOne('/api/auth/csrf').flush(csrf);const proof=http.expectOne('/api/auth/reauthenticate');expect(proof.request.body).toEqual({currentPassword:'current-password'});proof.flush(null);
    http.expectOne('/api/employees/target/global-grants').flush([]);expect(component.grantsUnlocked()).toBe(true);expect(component.password()).toBe('');
  });
});
