package com.example.boot4smoke;

import io.github.dev_abdulhay.telegramauth.pin.PinSidResolver;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class SmokeApp {

    public static void main(String[] args) {
        SpringApplication.run(SmokeApp.class, args);
    }

    /** The PIN gate filter needs one; a real host reads the sid from its own token. */
    @Bean
    PinSidResolver pinSidResolver() {
        return request -> request.getHeader("X-Sid");
    }
}
