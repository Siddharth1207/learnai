package com.learnai.property;

import java.util.List;
import java.util.Optional;

import org.springframework.data.mongodb.repository.MongoRepository;

public interface ServiceOrderRepository extends MongoRepository<PaidServiceOrder, String> {

    List<PaidServiceOrder> findByPropertyIdOrderByPurchasedAtDesc(String propertyId);

    Optional<PaidServiceOrder> findFirstByPaymentOrderId(String razorpayOrderId);

    Optional<PaidServiceOrder> findFirstByPaymentPaymentId(String razorpayPaymentId);
}
