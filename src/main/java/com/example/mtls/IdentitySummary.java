package com.example.mtls;

/**
 * Lightweight snapshot of the client certificate currently held by the
 * {@link MtlsHttpClient}'s {@code SSLFactory}. Returned by the admin endpoints
 * so an operator (or the manual rotation manifest) can verify which cert
 * generation is live in the JVM without inspecting files on disk.
 */
public record IdentitySummary(String subject, String serial, String notAfter) {
}
