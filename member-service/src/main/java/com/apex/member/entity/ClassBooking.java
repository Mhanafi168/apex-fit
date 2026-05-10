package com.apex.member.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

/**
 * Booking of a gym class by a member (class identity lives in trainer-service).
 *
 * <p>OCL (informal constraints):
 * <pre>
 * context ClassBooking inv:
 *   memberId &gt; 0 and classId &gt; 0
 * </pre>
 */
@Entity
@Table(name = "class_bookings")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClassBooking {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long memberId;

    @Column(nullable = false)
    private Long classId;

    @Column(length = 255)
    private String className;

    @Column(length = 255)
    private String trainerName;
    private LocalDateTime classDateTime;

    @Enumerated(EnumType.STRING)
    private BookingStatus status;

    private LocalDateTime bookedAt;
    private LocalDateTime cancelledAt;

    @Column(columnDefinition = "TEXT")
    private String notes;

    @PrePersist
    protected void onCreate() {
        bookedAt = LocalDateTime.now();
        if (status == null) status = BookingStatus.CONFIRMED;
    }

    public enum BookingStatus { CONFIRMED, CANCELLED, ATTENDED, NO_SHOW }
}
