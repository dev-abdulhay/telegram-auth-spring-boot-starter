package com.example.demo;

import io.github.dev_abdulhay.telegramauth.pin.BasePinDevice;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "demo_pin_device")
public class DemoPinDevice extends BasePinDevice {
}
