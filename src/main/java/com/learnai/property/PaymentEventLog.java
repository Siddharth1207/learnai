package com.learnai.property;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Writes the payment audit trail and mirrors important events to the application log. */
@Component
public class PaymentEventLog {

    private static final Logger log = LoggerFactory.getLogger(PaymentEventLog.class);

    private final PaymentEventRepository events;
    private final Clock clock;

    @Autowired
    public PaymentEventLog(PaymentEventRepository events) {
        this(events, Clock.systemUTC());
    }

    PaymentEventLog(PaymentEventRepository events, Clock clock) {
        this.events = events;
        this.clock = clock;
    }

    public PaymentEvent record(PaidServiceOrder order, PaymentEventType type, String message, String reference) {
        Instant now = clock.instant();
        PaymentEvent event = new PaymentEvent(UUID.randomUUID().toString(), order.id(), order.propertyId(),
                order.service().name(), type, message, reference, now);
        events.save(event);
        log.info("payment {} order={} property={} service={} ref={}{}", type, order.id(), order.propertyId(),
                order.service(), reference, message == null ? "" : " (" + message + ")");
        return event;
    }

    public List<PaymentEvent> history(String orderId) {
        return events.findByOrderIdOrderByOccurredAtAsc(orderId);
    }
}
