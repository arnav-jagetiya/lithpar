package com.stockguard.product.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record CreateProductRequest(
        @NotBlank(message = "SKU must not be blank")
        @Size(max = 100, message = "SKU must not exceed 100 characters")
        String sku,

        @NotBlank(message = "Product name must not be blank")
        @Size(max = 255, message = "Product name must not exceed 255 characters")
        String name,

        String description,

        @Size(max = 20, message = "baseUom must not exceed 20 characters")
        String baseUom,

        Boolean allowFractional,

        @DecimalMin(value = "0", inclusive = true, message = "reorderThreshold must not be negative")
        @Digits(integer = 15, fraction = 4, message = "reorderThreshold must have at most 15 integer digits and 4 fractional digits")
        BigDecimal reorderThreshold
) {
    public CreateProductRequest(String sku, String name, String description) {
        this(sku, name, description, null, null, null);
    }
}
