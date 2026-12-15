package com.syncra.protocol;

import java.io.IOException;

/**
 * Thrown when an incoming TCP frame or UDP discovery beacon violates Syncra's wire format.
 */
public class ProtocolException extends IOException {

    public ProtocolException(String message) {
        super(message);
    }

    public ProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
