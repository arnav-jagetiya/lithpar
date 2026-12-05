package com.stockguard.shared.validation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.stockguard.shared.JacksonConfig;
import com.stockguard.shared.exception.InvalidOperationException;
import com.stockguard.shared.jackson.QuantityPlainStringSerializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NumericQuantityValidatorTest {

    private record QuantityDto(
            @JsonSerialize(using = QuantityPlainStringSerializer.class) BigDecimal quantity
    ) {}

    private record MonetaryDto(BigDecimal totalAmount) {}

    @Test
    @DisplayName("Normalizes valid decimal quantities and rejects >4 non-zero decimal digits")
    void validatesFractionalBoundsAndNoSilentRounding() {
        assertThat(NumericQuantityValidator.toPlainString(new BigDecimal("12.5000"))).isEqualTo("12.5");
        assertThat(NumericQuantityValidator.toPlainString(new BigDecimal("-0.00"))).isEqualTo("0");

        BigDecimal accepted = NumericQuantityValidator.validatePositive(new BigDecimal("10.12340"), "quantity", true);
        assertThat(accepted).isEqualByComparingTo("10.1234");
        assertThat(accepted.toPlainString()).isEqualTo("10.1234");

        BigDecimal max = NumericQuantityValidator.validatePositive(new BigDecimal("999999999999999.9999"), "quantity", true);
        assertThat(max).isEqualByComparingTo("999999999999999.9999");

        assertThatThrownBy(() -> NumericQuantityValidator.validatePositive(new BigDecimal("10.12345"), "quantity", true))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("fractional scale");

        assertThatThrownBy(() -> NumericQuantityValidator.validatePositive(new BigDecimal("1000000000000000"), "quantity", true))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("integer digits");

        assertThatThrownBy(() -> NumericQuantityValidator.validatePositive(BigDecimal.ZERO, "quantity", true))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("strictly positive");
    }

    @Test
    @DisplayName("Enforces whole numbers on discrete UOM while accepting integer values formatted with trailing zeros")
    void enforcesDiscreteConstraint() {
        assertThat(NumericQuantityValidator.validatePositive(new BigDecimal("10.0000"), "quantity", false))
                .isEqualByComparingTo("10");

        assertThat(NumericQuantityValidator.validateNonNegative(BigDecimal.ZERO, "reorderThreshold", false))
                .isEqualByComparingTo("0");

        assertThat(NumericQuantityValidator.validateNonZeroDelta(new BigDecimal("-4.00"), "delta", false))
                .isEqualByComparingTo("-4");

        assertThatThrownBy(() -> NumericQuantityValidator.validatePositive(new BigDecimal("0.5"), "quantity", false))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("discrete");

        assertThatThrownBy(() -> NumericQuantityValidator.validateNonZeroDelta(BigDecimal.ZERO, "delta", true))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("must not be zero");
    }

    @Test
    @DisplayName("JacksonConfig avoids scientific notation while QuantityPlainStringSerializer writes canonical decimal strings")
    void jacksonSerializationContracts() throws Exception {
        ObjectMapper mapper = new JacksonConfig().objectMapper();

        String qtyJson = mapper.writeValueAsString(new QuantityDto(new BigDecimal("12.5000")));
        assertThat(qtyJson).isEqualTo("{\"quantity\":\"12.5\"}");

        String largeQtyJson = mapper.writeValueAsString(new QuantityDto(new BigDecimal("1E+3")));
        assertThat(largeQtyJson).isEqualTo("{\"quantity\":\"1000\"}");

        String moneyJson = mapper.writeValueAsString(new MonetaryDto(new BigDecimal("1E+3")));
        assertThat(moneyJson).isEqualTo("{\"totalAmount\":1000}");
    }
}
