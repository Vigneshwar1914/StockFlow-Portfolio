package com.stockflow;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class StockFlowApplication {
    public static void main(String[] args) {
        if (args.length > 0 && ("bootstrap-admin".equals(args[0]) || "recover-admin".equals(args[0]))) {
            com.stockflow.employee.AdministratorConsole.run(args);
            return;
        }
        SpringApplication.run(StockFlowApplication.class, args);
    }
}
