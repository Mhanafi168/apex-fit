package com.apex.member.service;

import com.apex.member.entity.*;
import com.apex.member.repository.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
@Slf4j
public class MemberService {

    private final MemberRepository memberRepository;
    private final ClassBookingRepository bookingRepository;
    private final RestTemplate restTemplate;

    @Value("${apex.trainer-service.base-url:http://localhost:8083}")
    private String trainerBaseUrl;

    @Value("${apex.payment-service.base-url:http://localhost:8084}")
    private String paymentBaseUrl;

    public MemberService(MemberRepository memberRepository,
                         ClassBookingRepository bookingRepository,
                         RestTemplate restTemplate) {
        this.memberRepository = memberRepository;
        this.bookingRepository = bookingRepository;
        this.restTemplate = restTemplate;
    }

    @Transactional
    public Member createMember(Member member) {
        if (memberRepository.existsByEmail(member.getEmail())) {
            throw new IllegalArgumentException("Email already registered: " + member.getEmail());
        }
        if (member.getMembershipStartDate() == null) {
            member.setMembershipStartDate(LocalDate.now());
        }
        if (member.getMembershipEndDate() == null) {
            member.setMembershipEndDate(LocalDate.now().plusMonths(1));
        }
        return memberRepository.save(member);
    }

    public Member getMemberById(Long id) {
        return memberRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Member not found: " + id));
    }

    public Member getMemberByUserId(Long userId) {
        return memberRepository.findByUserId(userId)
                .orElseThrow(() -> new IllegalArgumentException("Member not found for user: " + userId));
    }

    public List<Member> getAllMembers() {
        return memberRepository.findAll();
    }

    @Transactional
    public Member updateMember(Long id, Member updated) {
        Member existing = getMemberById(id);
        existing.setFullName(updated.getFullName());
        existing.setPhoneNumber(updated.getPhoneNumber());
        existing.setAddress(updated.getAddress());
        existing.setMembershipType(updated.getMembershipType());
        existing.setMembershipEndDate(updated.getMembershipEndDate());
        return memberRepository.save(existing);
    }

    @Transactional
    public void suspendMember(Long id) {
        Member m = getMemberById(id);
        m.setStatus(Member.MembershipStatus.SUSPENDED);
        memberRepository.save(m);
    }

    // ── Bookings ──────────────────────────────────────────────────────────────

    @Transactional
    public ClassBooking bookClass(ClassBooking booking) {
        // PAYMENT VALIDATION: Check if member has made a payment for class booking
        if (!hasMemberPaidForClassBooking(booking.getMemberId())) {
            throw new ResponseStatusException(HttpStatus.PAYMENT_REQUIRED,
                    "Payment required: Member must complete a payment before booking a class");
        }

        boolean alreadyBooked = bookingRepository.existsByMemberIdAndClassIdAndStatusNot(
                booking.getMemberId(), booking.getClassId(), ClassBooking.BookingStatus.CANCELLED);
        if (alreadyBooked) {
            throw new IllegalStateException("Member already booked this class");
        }
        incrementClassEnrollment(booking.getClassId());
        try {
            return bookingRepository.save(booking);
        } catch (RuntimeException e) {
            // Best-effort compensation for cross-service consistency.
            try {
                decrementClassEnrollment(booking.getClassId());
            } catch (RuntimeException ignored) {}
            throw e;
        }
    }

    public List<ClassBooking> getBookingsByMember(Long memberId) {
        return bookingRepository.findByMemberId(memberId);
    }

    /**
     * Admin: all bookings for the class (including cancelled).
     * Trainer: only if they own the class; excludes cancelled rows from the roster view.
     */
    public List<ClassBooking> getBookingsForClass(Long classId, boolean isAdmin,
                                                  Long jwtUserId, String authorizationHeader) {
        if (!isAdmin) {
            if (jwtUserId == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Please log in again — your session token needs to be refreshed.");
            }
            Long classTrainerId = getTrainerIdOwningClass(classId);
            Long myTrainerId = getTrainerRecordIdForUser(jwtUserId, authorizationHeader);
            if (classTrainerId == null || myTrainerId == null || !Objects.equals(classTrainerId, myTrainerId)) {
                throw new AccessDeniedException("You can only view bookings for your own classes.");
            }
            return bookingRepository.findByClassId(classId).stream()
                    .filter(b -> b.getStatus() != ClassBooking.BookingStatus.CANCELLED)
                    .toList();
        }
        return bookingRepository.findByClassId(classId);
    }

    @Transactional
    public ClassBooking cancelBooking(Long bookingId) {
        ClassBooking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found: " + bookingId));
        if (booking.getStatus() == ClassBooking.BookingStatus.CANCELLED) {
            return booking;
        }
        booking.setStatus(ClassBooking.BookingStatus.CANCELLED);
        booking.setCancelledAt(LocalDateTime.now());
        ClassBooking saved = bookingRepository.save(booking);
        decrementClassEnrollment(booking.getClassId());
        return saved;
    }

    private String paymentBase() {
        String b = paymentBaseUrl == null ? "" : paymentBaseUrl.trim();
        return b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    private String trainerBase() {
        String b = trainerBaseUrl == null ? "" : trainerBaseUrl.trim();
        return b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    private boolean hasMemberPaidForClassBooking(Long memberId) {
        String url = paymentBase() + "/api/payments/member/" + memberId + "/has-class-payment";
        try {
            ResponseEntity<Map> res = restTemplate.getForEntity(url, Map.class);
            Map body = res.getBody();
            if (!res.getStatusCode().is2xxSuccessful() || body == null) {
                log.debug("Payment service returned no payment check response for member {}", memberId);
                return false;
            }
            Object hasPayment = body.get("hasPayment");
            return hasPayment instanceof Boolean && (Boolean) hasPayment;
        } catch (RestClientException e) {
            log.warn("Payment service check failed for member {}: {}", memberId, e.getMessage(), e);
            throw new IllegalStateException("Unable to verify payment status");
        }
    }

    private Long getTrainerIdOwningClass(Long classId) {
        String url = trainerBase() + "/api/trainers/classes/" + classId;
        try {
            ResponseEntity<Map> res = restTemplate.getForEntity(url, Map.class);
            if (!res.getStatusCode().is2xxSuccessful() || res.getBody() == null) {
                throw new IllegalStateException("Trainer service returned no class payload");
            }
            return extractLong(res.getBody(), "trainerId");
        } catch (RestClientException e) {
            log.warn("Trainer service class lookup failed for {}: {}", classId, e.getMessage(), e);
            throw new IllegalStateException("Unable to load class from trainer service");
        }
    }

    private Long getTrainerRecordIdForUser(Long userId, String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
            throw new IllegalStateException("Missing bearer token for trainer lookup");
        }
        String url = trainerBase() + "/api/trainers/user/" + userId;
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.AUTHORIZATION, authorizationHeader);
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<Map> res = restTemplate.exchange(url, HttpMethod.GET, entity, Map.class);
            if (!res.getStatusCode().is2xxSuccessful() || res.getBody() == null) {
                throw new IllegalStateException("Trainer service returned no trainer payload");
            }
            return extractLong(res.getBody(), "id");
        } catch (RestClientException e) {
            log.warn("Trainer service user lookup failed for {}: {}", userId, e.getMessage(), e);
            throw new IllegalStateException("Unable to resolve trainer profile");
        }
    }

    private void incrementClassEnrollment(Long classId) {
        String url = trainerBase() + "/api/trainers/classes/" + classId + "/enroll";
        try {
            restTemplate.exchange(url, HttpMethod.PUT, HttpEntity.EMPTY, Map.class);
        } catch (RestClientException e) {
            log.warn("Trainer service enrollment increment failed for class {}: {}", classId, e.getMessage(), e);
            throw new IllegalStateException("Unable to reserve a spot for this class");
        }
    }

    private void decrementClassEnrollment(Long classId) {
        String url = trainerBase() + "/api/trainers/classes/" + classId + "/unenroll";
        try {
            restTemplate.exchange(url, HttpMethod.PUT, HttpEntity.EMPTY, Map.class);
        } catch (RestClientException e) {
            log.warn("Trainer service enrollment decrement failed for class {}: {}", classId, e.getMessage(), e);
            throw new IllegalStateException("Unable to release class enrollment");
        }
    }

    private static Long extractLong(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (v instanceof Number n) {
            return n.longValue();
        }
        return null;
    }
}
