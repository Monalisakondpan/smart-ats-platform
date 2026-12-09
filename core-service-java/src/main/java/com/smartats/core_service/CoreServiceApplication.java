package com.smartats.core_service;

import com.smartats.core_service.admin.AdminCommands;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class CoreServiceApplication {

    public static void main(String[] args) {
        // "java -jar core-service.jar create-recruiter ..." runs an admin task and exits.
        // Anything else starts the normal web service.
        if (AdminCommands.isAdminCommand(args)) {
            System.exit(AdminCommands.run(args));
        }
        SpringApplication.run(CoreServiceApplication.class, args);
    }

}
