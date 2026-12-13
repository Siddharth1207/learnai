package com.learnai.property;

import java.time.Instant;
import java.util.List;

import org.springframework.data.mongodb.repository.MongoRepository;

public interface PaymentEventRepository extends MongoRepository<PaymentEvent, String> {

    List<PaymentEvent> findByOrderIdOrderByOccurredAtAsc(String orderId);
}
