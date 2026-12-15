package com.example.demo;

import io.github.dev_abdulhay.telegramauth.pin.BasePinSession;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "demo_pin_session")
public class DemoPinSession extends BasePinSession {
}
