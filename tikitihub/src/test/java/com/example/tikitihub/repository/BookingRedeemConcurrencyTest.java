package com.example.tikitihub.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.tikitihub.model.Booking;
import com.example.tikitihub.model.Ticket;
import com.example.tikitihub.model.TicketStatus;
import com.example.tikitihub.model.User;
import com.example.tikitihub.model.UserRole;

@SpringBootTest
class BookingRedeemConcurrencyTest {

    @Autowired private BookingRepository bookingRepo;
    @Autowired private TicketRepository ticketRepo;
    @Autowired private UserRepository userRepo;
    @Autowired private PlatformTransactionManager txManager;

    @AfterEach
    void cleanup() {
        bookingRepo.deleteAll();
        ticketRepo.deleteAll();
        userRepo.deleteAll();
    }

    @Test
    void sameQrScannedAtManyGatesAtOnceIsAdmittedExactlyOnce() throws Exception {
        User organizer = user("gate-organizer@example.com", UserRole.ROLE_AGENT);
        User buyer = user("gate-buyer@example.com", UserRole.ROLE_CUSTOMER);

        Ticket event = new Ticket();
        event.setEventName("Gate Race");
        event.setVenue("Venue");
        event.setEventDate(LocalDateTime.now().plusDays(1));
        event.setPrice(BigDecimal.TEN);
        event.setTotalQuantity(10);
        event.setRemainingQuantity(10);
        event.setStatus(TicketStatus.UPCOMING);
        event.setOrganizer(organizer);
        event = ticketRepo.save(event);

        Booking booking = new Booking();
        booking.setBuyer(buyer);
        booking.setEventTicket(event);
        booking.setQuantity(1);
        final Long bookingId = bookingRepo.save(booking).getId();

        final int gates = 10;
        ExecutorService executor = Executors.newFixedThreadPool(gates);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(gates);
        AtomicInteger admitted = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();

        for (int i = 0; i < gates; i++) {
            executor.submit(() -> {
                try {
                    start.await();
                    Integer updated = new TransactionTemplate(txManager).execute(
                            s -> bookingRepo.markRedeemedIfUnused(bookingId, LocalDateTime.now()));
                    if (updated != null && updated == 1) admitted.incrementAndGet();
                    else rejected.incrementAndGet();
                } catch (Exception e) {
                    errors.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        start.countDown();
        assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
        executor.shutdown();

        assertThat(errors.get()).isZero();
        assertThat(admitted.get()).as("exactly one gate admits the ticket").isEqualTo(1);
        assertThat(rejected.get()).isEqualTo(gates - 1);
        assertThat(bookingRepo.findById(bookingId).orElseThrow().getStatus()).isEqualTo("REDEEMED");
    }

    private User user(String email, UserRole role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName(email);
        u.setPassword("$2a$10$dummyHashedPasswordForTestsOnly");
        u.setRole(role);
        u.setEnabled(true);
        return userRepo.save(u);
    }
}
