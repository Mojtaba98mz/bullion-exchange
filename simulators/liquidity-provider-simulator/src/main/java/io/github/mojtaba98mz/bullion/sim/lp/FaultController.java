package io.github.mojtaba98mz.bullion.sim.lp;

import jakarta.validation.Valid;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Business-level faults for tests. Network faults (slow, unreachable) come from Toxiproxy instead. */
@RestController
class FaultController {

    record Faults(@PositiveOrZero int rejectNext) {
    }

    private final FillBook book;

    FaultController(FillBook book) {
        this.book = book;
    }

    @PostMapping("/admin/faults")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void script(@Valid @RequestBody Faults faults) {
        book.rejectNext(faults.rejectNext());
    }

    @DeleteMapping("/admin/faults")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void clear() {
        book.rejectNext(0);
    }
}
