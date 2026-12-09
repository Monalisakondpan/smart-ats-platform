package com.smartats.core_service.admin;

import com.smartats.core_service.CoreServiceApplication;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.User;
import com.smartats.core_service.service.AuthService;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.Console;
import java.util.Arrays;

/**
 * Admin tasks run on the server, from a terminal. There is NO web URL for these:
 * only someone who can log in to the server (and reach the database) can create a recruiter.
 *
 * Usage:
 *   java -jar core-service.jar create-recruiter "Full Name" email@company.com
 *
 * The password is never typed on the command line (it would end up in shell history
 * and be visible to other users in the process list). It is read from:
 *   1. the RECRUITER_PASSWORD environment variable, if set (for scripts), otherwise
 *   2. a hidden prompt in the terminal, asked twice.
 */
public final class AdminCommands {

    static final String CREATE_RECRUITER = "create-recruiter";
    static final String PASSWORD_ENV = "RECRUITER_PASSWORD";

    private AdminCommands() {
    }

    public static boolean isAdminCommand(String[] args) {
        return args.length > 0 && CREATE_RECRUITER.equals(args[0]);
    }

    /** Runs the command and returns the process exit code (0 = success). */
    public static int run(String[] args) {
        if (args.length != 3) {
            System.err.println("Usage: java -jar core-service.jar " + CREATE_RECRUITER + " \"Full Name\" email@company.com");
            System.err.println("Password: set " + PASSWORD_ENV + ", or type it when asked.");
            return 2;
        }
        String fullName = args[1];
        String email = args[2];

        String password = readPassword();
        if (password == null) {
            return 2;
        }

        // Start Spring WITHOUT the web server: we only need the database and AuthService.
        // So this can run while the real service is up on port 8080.
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(CoreServiceApplication.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false)
                .properties(
                        "logging.level.root=WARN",
                        // the "JWT_SECRET is not set" warning is about web logins; irrelevant here
                        "logging.level.com.smartats.core_service.security=ERROR")
                .run()) {

            User created = context.getBean(AuthService.class).createRecruiter(fullName, email, password);
            System.out.println("Created recruiter #" + created.getId() + ": "
                    + created.getFullName() + " <" + created.getEmail() + ">");
            return 0;

        } catch (ApiException e) {
            // Same rules as sign-up: short password, bad email, email already used...
            System.err.println("Not created: " + e.getMessage());
            return 1;
        }
    }

    private static String readPassword() {
        String fromEnv = System.getenv(PASSWORD_ENV);
        if (fromEnv != null && !fromEnv.isEmpty()) {
            return fromEnv;
        }
        Console console = System.console();
        if (console == null) {
            System.err.println("No terminal to ask for the password. Set the " + PASSWORD_ENV + " environment variable.");
            return null;
        }
        char[] first = console.readPassword("Password for the new recruiter: ");
        char[] second = console.readPassword("Repeat the password: ");
        try {
            if (first == null || second == null || !Arrays.equals(first, second)) {
                System.err.println("The passwords do not match.");
                return null;
            }
            return new String(first);
        } finally {
            // Do not leave the password lying around in memory longer than needed
            if (first != null) {
                Arrays.fill(first, '\0');
            }
            if (second != null) {
                Arrays.fill(second, '\0');
            }
        }
    }
}
