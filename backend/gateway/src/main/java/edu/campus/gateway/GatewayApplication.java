package edu.campus.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Starts the gateway (port 8080): the one address the web app and other clients call. It forwards
 * each request to core-app, registration-service or notification-service (routes in
 * {@code application.yml}) and answers with problem JSON when it cannot ({@link GatewayProblemHandler}).
 */
@SpringBootApplication
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
