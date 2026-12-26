package com.falcon.services.net;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Hardened transport wrapper that validates every outbound HTTP request against
 * SandboxTargetPolicy immediately before delegating to the underlying HTTP client.
 * Enforces Redirect.NEVER to prevent automatic redirect-based destination bypass.
 * Employs lazy client initialization so zero network sockets or loopback selectors
 * are allocated upon class construction or before destination validation.
 */
public final class GuardedTransport {

    @FunctionalInterface
    public interface TransportDelegate {
        <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler)
            throws IOException, InterruptedException;
    }

    private volatile TransportDelegate delegate;
    private final boolean lazyDefault;

    public GuardedTransport() {
        this.delegate = null;
        this.lazyDefault = true;
    }

    public GuardedTransport(HttpClient client) {
        if (client == null) {
            throw new IllegalArgumentException("HttpClient cannot be null");
        }
        if (client.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: HttpClient must have followRedirects set to NEVER, got: " 
                + client.followRedirects());
        }
        this.delegate = client::send;
        this.lazyDefault = false;
    }

    public GuardedTransport(TransportDelegate delegate) {
        if (delegate == null) {
            throw new IllegalArgumentException("TransportDelegate cannot be null");
        }
        this.delegate = delegate;
        this.lazyDefault = false;
    }

    /**
     * Constructs a standard java.net.http.HttpClient configured with Redirect.NEVER
     * and a 15-second connect timeout.
     */
    public static HttpClient createDefaultHttpClient() {
        return HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(15))
            .build();
    }

    private TransportDelegate getOrCreateDelegate() {
        if (delegate == null && lazyDefault) {
            synchronized (this) {
                if (delegate == null && lazyDefault) {
                    HttpClient client = createDefaultHttpClient();
                    delegate = client::send;
                }
            }
        }
        if (delegate == null) {
            throw new IllegalStateException("GuardedTransport delegate is not configured");
        }
        return delegate;
    }

    /**
     * Validates the request URI against SandboxTargetPolicy and dispatches the request.
     * If the destination is rejected, SandboxGuardViolation is thrown BEFORE the delegate
     * is invoked or initialized, guaranteeing zero network socket activity.
     */
    public final <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler)
            throws IOException, InterruptedException {
        if (request == null) {
            throw new SandboxGuardViolation("HttpRequest cannot be null");
        }

        // 1. Mandatory Pre-Transport Destination Validation
        SandboxTargetPolicy.validateUri(request.uri());

        // 2. Dispatch to delegate (lazily initialized after validation passes)
        HttpResponse<T> response = getOrCreateDelegate().send(request, responseBodyHandler);

        // 3. Ensure 3xx redirects are surfaced as errors rather than followed; validate Location if present
        if (response != null && response.statusCode() >= 300 && response.statusCode() < 400) {
            String location = response.headers().firstValue("Location").orElse(null);
            if (location != null && !location.isBlank()) {
                try {
                    URI targetUri = URI.create(location);
                    if (targetUri.isAbsolute()) {
                        SandboxTargetPolicy.validateUri(targetUri);
                    }
                } catch (SandboxGuardViolation sgv) {
                    throw sgv;
                } catch (Exception ex) {
                    throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Malformed redirect Location header: " + ex.getMessage());
                }
            }
        }

        return response;
    }

    /**
     * Convenience method for String-based body handling.
     */
    public final HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException {
        return send(request, HttpResponse.BodyHandlers.ofString());
    }
}
