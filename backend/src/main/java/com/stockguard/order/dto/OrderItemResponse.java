package com.stockguard.order.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.stockguard.order.domain.OrderItem;
import com.stockguard.shared.jackson.QuantityPlainStringSerializer;
import com.stockguard.shared.validation.NumericQuantityValidator;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderItemResponse(
        UUID id,
        int lineNumber,
        UUID productId,
        String skuSnapshot,
        String nameSnapshot,
        String uomSnapshot,
        @JsonSerialize(using = QuantityPlainStringSerializer.class)
        BigDecimal quantity,
        BigDecimal unitPrice,
        Instant createdAt
) {
    public OrderItemResponse {
        quantity = NumericQuantityValidator.normalize(quantity);
    }

    public static OrderItemResponse fromDomain(OrderItem item) {
        return new OrderItemResponse(
                item.getId(),
                item.getLineNumber(),
                item.getProductId(),
                item.getSkuSnapshot(),
                item.getNameSnapshot(),
                item.getUomSnapshot(),
                item.getQuantityDecimal(),
                item.getUnitPrice(),
                item.getCreatedAt()
        );
    }
}
