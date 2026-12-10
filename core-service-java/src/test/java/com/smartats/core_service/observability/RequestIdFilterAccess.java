package com.smartats.core_service.observability;

/** Test access to the package-private log sanitiser. */
public final class RequestIdFilterAccess {

    private RequestIdFilterAccess() {
    }

    public static String forLog(String value) {
        return RequestIdFilter.forLog(value);
    }
}
