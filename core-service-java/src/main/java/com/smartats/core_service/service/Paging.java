package com.smartats.core_service.service;

import com.smartats.core_service.exception.ApiException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;

/** Checks page and size from the browser, in one place for every list endpoint. */
public final class Paging {

    /** Text, not a number, because annotation defaults (@RequestParam) must be text. */
    public static final String DEFAULT_SIZE = "20";
    /** Without a cap, ?size=1000000 would bring back "everything at once" again. */
    public static final int MAX_SIZE = 100;

    private Paging() {
    }

    /**
     * The sort must end with a unique column (id). Otherwise rows with equal values (the same
     * score, the same time) can come back in a different order on each query, and a row can then
     * appear on two pages or on none.
     */
    public static PageRequest of(int page, int size, Sort sort) {
        if (page < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "page must be 0 or more.");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "size must be between 1 and " + MAX_SIZE + ".");
        }
        return PageRequest.of(page, size, sort);
    }
}
