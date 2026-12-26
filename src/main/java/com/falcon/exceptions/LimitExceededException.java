package com.falcon.exceptions;

/**
 * Thrown by services when an action would exceed the user's plan limit.
 * Unchecked so existing callers keep their signatures; UI callers catch it explicitly.
 */
public class LimitExceededException extends RuntimeException {
    public LimitExceededException(String message) {
        super(message);
    }
}
