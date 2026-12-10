package ro.upt.laundry.core.controller;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ro.upt.laundry.core.dto.CreateFaultRequest;
import ro.upt.laundry.core.auth.AccountPrincipal;
import ro.upt.laundry.core.dto.FaultResponse;
import ro.upt.laundry.core.service.FaultService;

import java.util.List;

@RestController
@RequestMapping("/faults")
public class FaultController {

    private final FaultService faultService;

    public FaultController(FaultService faultService) {
        this.faultService = faultService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public FaultResponse report(@Valid @RequestBody CreateFaultRequest request,
                                @AuthenticationPrincipal AccountPrincipal account) {
        account.requireSelf(request.reportedBy());
        return faultService.report(new CreateFaultRequest(request.machineId(), account.id(), request.description()));
    }

    @GetMapping
    public List<FaultResponse> list(@RequestParam Long machineId) {
        return faultService.listByMachine(machineId);
    }
}
