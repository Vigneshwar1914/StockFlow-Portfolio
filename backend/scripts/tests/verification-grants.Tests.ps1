. "$PSScriptRoot\..\verification-grants.ps1"

Describe 'Test-VerificationAccountGrants' {
    $runtimeUser = 'stockflow_verify_migrator'
    $runtimePrivileges = @('SELECT', 'INSERT', 'UPDATE', 'DELETE')
    $runtimeUsage = 'GRANT USAGE ON *.* TO `stockflow_verify_migrator`@`127.0.0.1`'
    $runtimeSchema = 'GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES ON `stockflow_verify`.* TO `stockflow_verify_migrator`@`127.0.0.1`'

    It 'accepts MySQL privilege ordering and harmless case, whitespace, and identifier quoting differences' {
        $actual = @(
            ' grant   usage on *.* to ''stockflow_verify_migrator'' @ ''127.0.0.1'' ; ',
            'GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, REFERENCES, INDEX, ALTER ON "stockflow_verify".* TO "stockflow_verify_migrator"@"127.0.0.1"'
        )
        Test-VerificationAccountGrants -GrantLines $actual -Account $runtimeUser -AccountHost '127.0.0.1' `
            -Schema 'stockflow_verify' -SchemaPrivileges @('SELECT', 'INSERT', 'UPDATE', 'DELETE', 'CREATE', 'ALTER', 'INDEX', 'REFERENCES') |
            Should Be $true
    }

    It 'accepts the exact MySQL 8.4 grant lines observed for both verification accounts' {
        $actualRuntime = @(
            'GRANT USAGE ON *.* TO `stockflow_verify_runtime`@`127.0.0.1`',
            'GRANT SELECT, INSERT, UPDATE, DELETE ON `stockflow_verify`.* TO `stockflow_verify_runtime`@`127.0.0.1`'
        )
        $actualMigrator = @(
            'GRANT USAGE ON *.* TO `stockflow_verify_migrator`@`127.0.0.1`',
            'GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, REFERENCES, INDEX, ALTER ON `stockflow_verify`.* TO `stockflow_verify_migrator`@`127.0.0.1`'
        )
        (Test-VerificationAccountGrants -GrantLines $actualRuntime -Account 'stockflow_verify_runtime' `
            -AccountHost '127.0.0.1' -Schema 'stockflow_verify' -SchemaPrivileges @('SELECT', 'INSERT', 'UPDATE', 'DELETE')) |
            Should Be $true
        (Test-VerificationAccountGrants -GrantLines $actualMigrator -Account 'stockflow_verify_migrator' `
            -AccountHost '127.0.0.1' -Schema 'stockflow_verify' `
            -SchemaPrivileges @('SELECT', 'INSERT', 'UPDATE', 'DELETE', 'CREATE', 'ALTER', 'INDEX', 'REFERENCES')) |
            Should Be $true
    }

    It 'rejects extra global privileges even when the expected USAGE and schema grants are present' {
        $actual = @($runtimeUsage, $runtimeSchema, 'GRANT PROCESS ON *.* TO `stockflow_verify_runtime`@`127.0.0.1`')
        Test-VerificationAccountGrants -GrantLines $actual -Account $runtimeUser -AccountHost '127.0.0.1' `
            -Schema 'stockflow_verify' -SchemaPrivileges $runtimePrivileges | Should Be $false
    }

    It 'rejects schema privileges beyond the approved set' {
        $actual = @($runtimeUsage, 'GRANT SELECT, INSERT, UPDATE, DELETE, CREATE ON `stockflow_verify`.* TO `stockflow_verify_runtime`@`127.0.0.1`')
        Test-VerificationAccountGrants -GrantLines $actual -Account $runtimeUser -AccountHost '127.0.0.1' `
            -Schema 'stockflow_verify' -SchemaPrivileges $runtimePrivileges | Should Be $false
    }

    It 'rejects grants to another schema' {
        $actual = @($runtimeUsage, $runtimeSchema, 'GRANT SELECT ON `stockflow_local`.* TO `stockflow_verify_runtime`@`127.0.0.1`')
        Test-VerificationAccountGrants -GrantLines $actual -Account $runtimeUser -AccountHost '127.0.0.1' `
            -Schema 'stockflow_verify' -SchemaPrivileges $runtimePrivileges | Should Be $false
    }

    It 'rejects unexpected account names and hosts' {
        $wrongAccount = @($runtimeUsage, 'GRANT SELECT, INSERT, UPDATE, DELETE ON `stockflow_verify`.* TO `other_user`@`127.0.0.1`')
        $wrongHost = @($runtimeUsage, 'GRANT SELECT, INSERT, UPDATE, DELETE ON `stockflow_verify`.* TO `stockflow_verify_runtime`@`%`')
        (Test-VerificationAccountGrants -GrantLines $wrongAccount -Account $runtimeUser -AccountHost '127.0.0.1' `
            -Schema 'stockflow_verify' -SchemaPrivileges $runtimePrivileges) | Should Be $false
        (Test-VerificationAccountGrants -GrantLines $wrongHost -Account $runtimeUser -AccountHost '127.0.0.1' `
            -Schema 'stockflow_verify' -SchemaPrivileges $runtimePrivileges) | Should Be $false
    }

    It 'rejects grant option and role grants' {
        $grantOption = @($runtimeUsage, "$runtimeSchema WITH GRANT OPTION")
        $roleGrant = @($runtimeUsage, $runtimeSchema, 'GRANT `verification_role`@`%` TO `stockflow_verify_runtime`@`127.0.0.1`')
        (Test-VerificationAccountGrants -GrantLines $grantOption -Account $runtimeUser -AccountHost '127.0.0.1' `
            -Schema 'stockflow_verify' -SchemaPrivileges $runtimePrivileges) | Should Be $false
        (Test-VerificationAccountGrants -GrantLines $roleGrant -Account $runtimeUser -AccountHost '127.0.0.1' `
            -Schema 'stockflow_verify' -SchemaPrivileges $runtimePrivileges) | Should Be $false
    }

    It 'rejects missing or duplicate grants' {
        (Test-VerificationAccountGrants -GrantLines @($runtimeUsage) -Account $runtimeUser -AccountHost '127.0.0.1' `
            -Schema 'stockflow_verify' -SchemaPrivileges $runtimePrivileges) | Should Be $false
        (Test-VerificationAccountGrants -GrantLines @($runtimeUsage, $runtimeUsage, $runtimeSchema) -Account $runtimeUser -AccountHost '127.0.0.1' `
            -Schema 'stockflow_verify' -SchemaPrivileges $runtimePrivileges) | Should Be $false
    }
}
