package com.cartati.card.dto;

import java.util.List;
import java.util.function.Function;

import org.springframework.data.domain.Page;

/** A page of results, in a stable JSON shape (not Spring's Page, whose JSON may change between versions). */
public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

    public static <S, T> PageResponse<T> of(Page<S> page, Function<S, T> mapper) {
        return new PageResponse<>(page.getContent().stream().map(mapper).toList(), page.getNumber(),
                page.getSize(), page.getTotalElements(), page.getTotalPages());
    }
}
