package com.learnai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import com.learnai.payments.PaymentsProperties;

@SpringBootApplication
@EnableConfigurationProperties(PaymentsProperties.class)
public class LearnaiApplication {

	public static void main(String[] args) {
		SpringApplication.run(LearnaiApplication.class, args);
	}

}
