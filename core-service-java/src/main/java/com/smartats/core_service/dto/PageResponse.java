package com.smartats.core_service.dto;

import org.springframework.data.domain.Page;

import java.util.List;

/**
 * One page of a list, the same shape for every list endpoint:
 * {"items": [...], "page": 0, "size": 20, "totalItems": 45, "totalPages": 3}.
 *
 * Our own record instead of Spring's Page object: Page's JSON shape is an internal detail that
 * can change between Spring versions, and this API's shape must not.
 *
 * @param page 0 = the first page
 */
public record PageResponse<T>(List<T> items, int page, int size, long totalItems, int totalPages) {

    /** Page numbers and totals from the database page; items already turned into response objects. */
    public static <T> PageResponse<T> of(Page<?> source, List<T> items) {
        return new PageResponse<>(items, source.getNumber(), source.getSize(),
                source.getTotalElements(), source.getTotalPages());
    }
}
