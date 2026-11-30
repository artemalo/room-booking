package ru.piaois.rooms.api;

import org.springframework.web.bind.annotation.*;
import ru.piaois.rooms.measurement.AcquisitionService;
import ru.piaois.rooms.measurement.AcquisitionSettings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/acquisition")
@Tag(name = "Измерения", description = "Чтение учебного CSV и состояние источника. Для сброса нужен вход участника.")
public class AcquisitionController {
    private final AcquisitionService service;
    private final ru.piaois.rooms.booking.DemoUsers users;

    public AcquisitionController(AcquisitionService service, ru.piaois.rooms.booking.DemoUsers users) { this.service = service; this.users = users; }

    @ApiResponse(responseCode = "200", description = "Успешный ответ")
    @Operation(summary = "Получить состояние источника", description = "Возвращает параметры, состояние чтения и последние результаты в буфере.")
    @GetMapping
    public AcquisitionService.Snapshot snapshot() { return service.snapshot(); }

    @ApiResponse(responseCode = "200", description = "Успешный ответ")
    @Operation(summary = "Изменить настройки", description = "Доступно при остановленном источнике до начала серии.")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true, content=@Content(examples=@ExampleObject(value="{\"samplePeriodMs\":1000,\"quantumPercent\":1,\"bufferCapacity\":10,\"averagingWindow\":3}")))
    @ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest")
    @ApiResponse(responseCode = "409", ref = "#/components/responses/Conflict")
    @PutMapping("/settings")
    public AcquisitionService.Snapshot configure(@RequestBody AcquisitionSettings settings) {
        return service.configure(settings);
    }

    @ApiResponse(responseCode = "200", description = "Успешный ответ")
    @Operation(summary = "Запустить чтение", description = "Запускает последовательное чтение CSV по таймеру. В конце файла чтение останавливается.")
    @ApiResponse(responseCode = "409", ref = "#/components/responses/Conflict")
    @PostMapping("/start")
    public AcquisitionService.Snapshot start() { return service.start(); }

    @ApiResponse(responseCode = "200", description = "Успешный ответ")
    @Operation(summary = "Остановить чтение", description = "Сохраняет таблицу измерений, но подсказка источника становится неактуальной.")
    @PostMapping("/stop")
    public AcquisitionService.Snapshot stop() { return service.stop(); }

    @ApiResponse(responseCode = "200", description = "Успешный ответ")
    @Operation(summary = "Сбросить источник", description = "Только MEMBER. При остановленном источнике и явном подтверждении удаляет историю измерений и возвращает модельное время к началу файла.", security = @io.swagger.v3.oas.annotations.security.SecurityRequirement(name="basicAuth"))
    @ApiResponse(responseCode = "409", ref = "#/components/responses/Conflict")
    @PostMapping("/reset")
    public AcquisitionService.Snapshot reset(@RequestHeader(value="Authorization",required=false) String auth, @RequestParam(defaultValue = "false") boolean confirmed) {
        if (users.authenticate(auth).role()!=ru.piaois.rooms.booking.DemoUsers.Role.MEMBER)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,"Требуется роль MEMBER");
        if (!confirmed) throw new IllegalArgumentException("Подтвердите сброс измерений");
        return service.reset();
    }

    @ApiResponse(responseCode = "200", description = "Успешный ответ")
    @Operation(summary = "Прочитать записи вручную", description = "При остановленном источнике обрабатывает указанное число записей. Ручное чтение не делает подсказку актуальной.")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest")
    @ApiResponse(responseCode = "409", ref = "#/components/responses/Conflict")
    @PostMapping("/samples")
    public AcquisitionService.Snapshot readNext(@Parameter(description="Число записей от 1 до 10000", example="3") @RequestParam(defaultValue = "20") int count) {
        return service.readNext(count);
    }
}
