package com.sakshigautam.ledger.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sakshigautam.ledger.outbox.EventType;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class NotificationTest {

    private static final UUID FROM = UUID.randomUUID();
    private static final UUID TO = UUID.randomUUID();

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "DepositPosted    | to   | ₹1,500.00 was added to your account",
        "TransferPosted   | to   | You received ₹1,500.00",
        "TransferReversed | to   | ₹1,500.00 came back to you: a transfer was reversed",
        "HoldCaptured     | to   | You received ₹1,500.00 from a hold",
        "HoldCreated      | from | ₹1,500.00 is now on hold",
        "HoldReleased     | from | ₹1,500.00 is no longer on hold"
    })
    void tellsTheRightAccount(EventType type, String account, String message) {
        assertThat(Notification.about(new IncomingEvent(1, type, List.of(FROM, TO), 150_000)))
                .isEqualTo(new Notification(account.equals("to") ? TO : FROM, message));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "1 | ₹0.01", "100 | ₹1.00", "99999 | ₹999.99", "100000 | ₹1,000.00", "9999999 | ₹99,999.99",
        "10000000 | ₹1,00,000.00", "123456789 | ₹12,34,567.89", "1000000000 | ₹1,00,00,000.00"
    })
    void writesRupeesTheIndianWay(long paise, String rupees) {
        assertThat(Notification.rupees(paise)).isEqualTo(rupees);
    }

    @Test
    void ignoresFieldsItDoesNotKnow() {
        String json = "{\"eventId\": 7, \"type\": \"TransferPosted\", \"accountIds\": [\"%s\", \"%s\"], \"amountPaise\": 5, \"new\": 1}"
                .formatted(FROM, TO);
        assertThat(JsonMapper.shared().readValue(json, IncomingEvent.class).eventId()).isEqualTo(7);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "[]", "nonsense", "{\"eventId\": 7}",
        "{\"type\": \"TransferPosted\", \"accountIds\": [\"00000000-0000-0000-0000-000000000001\", \"00000000-0000-0000-0000-000000000002\"], \"amountPaise\": 5}"})
    void refusesIncompleteEvents(String json) {
        assertThatThrownBy(() -> JsonMapper.shared().readValue(json, IncomingEvent.class))
                .isInstanceOf(tools.jackson.core.JacksonException.class);
    }
}
