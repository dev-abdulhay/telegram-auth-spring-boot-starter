package com.example.demo;

import io.github.dev_abdulhay.telegramauth.pin.BasePinUser;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "demo_pin_user")
public class DemoPinUser extends BasePinUser {
}
