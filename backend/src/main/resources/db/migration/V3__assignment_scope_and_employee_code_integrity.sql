ALTER TABLE employee_warehouse_assignments
    ADD CONSTRAINT uq_ewa_assignment_scope UNIQUE (employee_id, id, warehouse_id);

ALTER TABLE employee_role_assignments
    DROP INDEX uq_employee_role_active,
    DROP COLUMN active_scope,
    ADD COLUMN warehouse_id BINARY(16) NULL AFTER warehouse_assignment_id;

UPDATE employee_role_assignments role_assignment
JOIN employee_warehouse_assignments warehouse_assignment
    ON warehouse_assignment.employee_id = role_assignment.employee_id
   AND warehouse_assignment.id = role_assignment.warehouse_assignment_id
SET role_assignment.warehouse_id = warehouse_assignment.warehouse_id;

ALTER TABLE employee_role_assignments
    ADD COLUMN active_scope VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (COALESCE(HEX(warehouse_id), 'ORGANIZATION')) STORED,
    ADD CONSTRAINT uq_employee_role_active UNIQUE (employee_id, role_code, active_scope, active_marker),
    ADD CONSTRAINT fk_era_employee_warehouse_scope
        FOREIGN KEY (employee_id, warehouse_assignment_id, warehouse_id)
        REFERENCES employee_warehouse_assignments (employee_id, id, warehouse_id),
    DROP CHECK ck_era_scope,
    ADD CONSTRAINT ck_era_scope CHECK (
        (role_code = 'SUPER_ADMIN' AND warehouse_assignment_id IS NULL AND warehouse_id IS NULL)
        OR (role_code <> 'SUPER_ADMIN' AND warehouse_assignment_id IS NOT NULL AND warehouse_id IS NOT NULL)
    ),
    ADD INDEX ix_era_warehouse_active (warehouse_id, active_marker);

