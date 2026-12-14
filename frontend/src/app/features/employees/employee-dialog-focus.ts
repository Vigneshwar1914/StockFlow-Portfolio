const FOCUSABLE='button:not([disabled]),a[href],input:not([disabled]),select:not([disabled]),textarea:not([disabled]),[tabindex]:not([tabindex="-1"])';

export function focusEmployeeDialog():void {
  queueMicrotask(()=>document.querySelector<HTMLElement>('[role="dialog"][aria-modal="true"] [autofocus]')?.focus());
}

export function restoreEmployeeFocus(target:HTMLElement|null):void {
  queueMicrotask(()=>{if(target?.isConnected)target.focus();});
}

export function trapEmployeeDialogTab(event:KeyboardEvent):void {
  if(event.key!=='Tab')return;
  const dialog=document.querySelector<HTMLElement>('[role="dialog"][aria-modal="true"]');
  if(!dialog)return;
  const controls=[...dialog.querySelectorAll<HTMLElement>(FOCUSABLE)];
  if(!controls.length){event.preventDefault();return;}
  const first=controls[0];const last=controls.at(-1)!;const active=document.activeElement;
  if(event.shiftKey&&(active===first||!dialog.contains(active))){event.preventDefault();last.focus();}
  else if(!event.shiftKey&&active===last){event.preventDefault();first.focus();}
}
