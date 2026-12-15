package ru.skycare.boardingpass.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.boardingpass.application.BoardingPassService;

@RestController
@Tag(name = "Пассажир и терминал", description = "Скан талона, обращение и услуги пассажира")
public class BoardingPassController {
    private final AccessControl access;
    private final BoardingPassService passes;

    public BoardingPassController(AccessControl access, BoardingPassService passes) {
        this.access = access;
        this.passes = passes;
    }

    @PostMapping("/api/v1/boarding-passes/parse")
    @Operation(summary = "Разбор штрихкода без создания обращения", description = "Роль: passenger_terminal. Ошибки: 422 BCBP_INVALID.")
    public BoardingPassResponse parse(@RequestHeader(value = "Authorization", required = false) String header,
                                      @Valid @RequestBody ParseRequest req) {
        access.require(header, Role.PASSENGER_TERMINAL);
        return BoardingPassResponse.from(passes.parse(req.barcode()));
    }
}
