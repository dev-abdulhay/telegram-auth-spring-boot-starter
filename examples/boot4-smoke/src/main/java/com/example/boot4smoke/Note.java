package com.example.boot4smoke;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/** One entity and repository, so Hibernate and Spring Data JPA auto-configure. */
@Entity
public class Note {
    @Id
    Long id;
}
