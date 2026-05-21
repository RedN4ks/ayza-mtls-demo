package com.example;

import jakarta.ws.rs.ApplicationPath;
import jakarta.ws.rs.core.Application;

/**
 * Roots JAX-RS at {@code /api}. The full URL of the orders endpoint when
 * deployed on TomEE with context "/demo" is therefore:
 *   http://localhost:8080/demo/api/orders
 */
@ApplicationPath("/api")
public class JaxRsApplication extends Application {
}
