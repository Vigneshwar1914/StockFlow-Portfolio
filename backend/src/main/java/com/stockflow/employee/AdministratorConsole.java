package com.stockflow.employee;

import com.stockflow.StockFlowApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import java.util.Arrays;
import java.util.UUID;

public final class AdministratorConsole {
    private AdministratorConsole() {}

    public static void run(String[] args) {
        var console = System.console();
        if (args.length != 1 || console == null) throw new IllegalStateException("Use an interactive maintenance console.");
        boolean bootstrap = args[0].equals("bootstrap-admin");
        String code = bootstrap ? console.readLine("Employee code: ") : null;
        String email = bootstrap ? console.readLine("Email: ") : null;
        String name = bootstrap ? console.readLine("First name: ") : null;
        UUID id = bootstrap ? null : UUID.fromString(console.readLine("Existing administrator UUID: "));
        char[] password = console.readPassword("New password: ");
        char[] confirm = console.readPassword("Confirm password: ");
        try {
            if (password == null || !Arrays.equals(password, confirm)) throw new IllegalArgumentException("Passwords must match.");
            try (var context = new SpringApplicationBuilder(StockFlowApplication.class).web(WebApplicationType.NONE).run()) {
                var maintenance = context.getBean(AdministratorMaintenance.class);
                if (bootstrap) maintenance.bootstrap(code, email, name, new String(password));
                else maintenance.recover(id, new String(password));
            }
            console.printf("Administrator maintenance committed.%n");
        } finally {
            if (password != null) Arrays.fill(password, '\0');
            if (confirm != null) Arrays.fill(confirm, '\0');
        }
    }
}
