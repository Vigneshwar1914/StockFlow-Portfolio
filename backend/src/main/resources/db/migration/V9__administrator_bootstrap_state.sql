CREATE TABLE administrator_bootstrap (
    singleton_id TINYINT NOT NULL PRIMARY KEY,
    completed BOOLEAN NOT NULL,
    CHECK (singleton_id = 1)
) ENGINE=InnoDB;

INSERT INTO administrator_bootstrap(singleton_id, completed)
SELECT 1, EXISTS(SELECT 1 FROM employee_role_assignments WHERE role_code = 'SUPER_ADMIN');
