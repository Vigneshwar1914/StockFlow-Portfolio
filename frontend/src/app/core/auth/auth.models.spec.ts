import { canReadInventoryCosts } from './auth.models';

describe('inventory financial visibility',()=>{
 it('allows purchase-cost readers and the effective global Super Admin grant only',()=>{
  const employee=(roles:Array<{role:string;warehouseId:string|null}>,globalCapabilities:('PURCHASE_COST_READ')[]=[])=>(
   {id:'employee-1',employeeCode:'EMP-1',email:'employee@example.test',firstName:null,lastName:null,roles,globalCapabilities});
  expect(canReadInventoryCosts(employee([],['PURCHASE_COST_READ']))).toBe(true);
  expect(canReadInventoryCosts(employee([{role:'SUPER_ADMIN',warehouseId:null}]))).toBe(true);
  expect(canReadInventoryCosts(employee([{role:'INVENTORY_MANAGER',warehouseId:'wh-1'}]))).toBe(false);
  expect(canReadInventoryCosts(employee([{role:'SUPER_ADMIN',warehouseId:'wh-1'}]))).toBe(false);
 });
});
