package com.example.demo;

import io.github.dev_abdulhay.telegramauth.pin.BasePinAuditEntry;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "demo_pin_audit")
public class DemoPinAuditEntry extends BasePinAuditEntry {
}
