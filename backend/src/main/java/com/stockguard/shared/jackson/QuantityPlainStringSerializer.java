package com.stockguard.shared.jackson;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.stockguard.shared.validation.NumericQuantityValidator;

import java.io.IOException;
import java.math.BigDecimal;

/**
 * Jackson serializer rendering {@link BigDecimal} quantities as canonical plain
 * decimal strings (e.g. {@code 12.5000 -> "12.5"}, {@code -0.0 -> "0"}) to avoid
 * JavaScript IEEE-754 floating-point precision loss per ADR-015.
 */
public class QuantityPlainStringSerializer extends JsonSerializer<BigDecimal> {

    @Override
    public void serialize(BigDecimal value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
        if (value == null) {
            gen.writeNull();
            return;
        }
        gen.writeString(NumericQuantityValidator.toPlainString(value));
    }
}
