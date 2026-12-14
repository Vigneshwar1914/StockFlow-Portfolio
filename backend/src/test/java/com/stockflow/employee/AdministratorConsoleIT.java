package com.stockflow.employee;

import com.stockflow.StockFlowApplication;
import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class AdministratorConsoleIT {
    @Autowired ApplicationContext context;

    @Test void maintenanceContextStartsWithoutAWebServer() {
        assertThat(context).isNotInstanceOf(WebApplicationContext.class);
        assertThat(context.getBean(AdministratorMaintenance.class)).isNotNull();
    }

    @Test void packagedEntryPointRejectsAdditionalArgumentsBeforeDatabaseAccess() {
        for (String command : new String[] {"bootstrap-admin", "recover-admin"}) {
            assertThatThrownBy(() -> StockFlowApplication.main(new String[] {command, "unexpected"}))
                    .isInstanceOf(IllegalStateException.class).hasMessage("Use an interactive maintenance console.");
        }
    }
}
