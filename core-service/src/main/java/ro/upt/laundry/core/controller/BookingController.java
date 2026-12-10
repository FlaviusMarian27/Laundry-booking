package ro.upt.laundry.core.controller;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ro.upt.laundry.core.dto.BookingResponse;
import ro.upt.laundry.core.dto.CreateBookingRequest;
import ro.upt.laundry.core.auth.AccountPrincipal;
import ro.upt.laundry.core.service.BookingService;

import java.util.List;

@RestController
@RequestMapping("/bookings")
public class BookingController {

    private final BookingService bookingService;

    public BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BookingResponse create(@Valid @RequestBody CreateBookingRequest request,
                                  @AuthenticationPrincipal AccountPrincipal account) {
        account.requireSelf(request.userId());
        return bookingService.create(new CreateBookingRequest(account.id(), request.machineId(),
                request.startTime(), request.endTime()));
    }

    @GetMapping("/{id}")
    public BookingResponse get(@PathVariable Long id, @AuthenticationPrincipal AccountPrincipal account) {
        return bookingService.get(id, account.admin() ? null : account.id());
    }

    @GetMapping
    public List<BookingResponse> listByUser(@RequestParam(required = false) Long userId,
                                            @AuthenticationPrincipal AccountPrincipal account) {
        if (!account.admin()) account.requireSelf(userId);
        return bookingService.listByUser(userId == null ? account.id() : userId);
    }

    @PostMapping("/{id}/cancel")
    public BookingResponse cancel(@PathVariable Long id, @AuthenticationPrincipal AccountPrincipal account) {
        return bookingService.cancel(id, account.admin() ? null : account.id());
    }

    @PostMapping("/{id}/start")
    public BookingResponse start(@PathVariable Long id, @AuthenticationPrincipal AccountPrincipal account) {
        return bookingService.start(id, account.id());
    }
}
