package ru.piaois.rooms.measurement;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongToIntFunction;

/** Сценарий внешних цифровых отсчетов, модель контроллера и отдельный приемник. */
public final class SeatCountSource implements MeasurementSource {
    private record Count(Instant measuredAt, long roomId, int occupiedSeats, int capacity) {}
    private final List<Count> records;
    private final DigitalOccupancyController controller;
    private final DigitalOccupancyController receiver;

    public SeatCountSource(Reader reader, LongToIntFunction capacityForRoom) throws IOException {
        this(reader, capacityForRoom, randomKey());
    }

    SeatCountSource(Reader reader, LongToIntFunction capacityForRoom, byte[] key) throws IOException {
        controller = new DigitalOccupancyController(key);
        receiver = new DigitalOccupancyController(key);
        var loaded = new ArrayList<Count>();
        try (var input = new BufferedReader(reader)) {
            String header = input.readLine();
            if (header == null || !header.replace("\uFEFF", "").equals("measuredAt,roomId,occupiedSeats")) {
                throw new IllegalArgumentException("Сценарий должен начинаться с measuredAt,roomId,occupiedSeats");
            }
            String line;
            int lineNumber = 1;
            while ((line = input.readLine()) != null) {
                lineNumber++;
                if (line.isBlank()) continue;
                if (loaded.size() >= 100000) throw invalid(lineNumber, "не более 100000 отсчетов");
                String[] fields = line.split(",", -1);
                if (fields.length != 3) throw invalid(lineNumber, "нужны время, аудитория и число мест");
                try {
                    Instant time = Instant.parse(fields[0].trim());
                    long roomId = Long.parseLong(fields[1].trim());
                    int seats = Integer.parseInt(fields[2].trim());
                    if (roomId < 1) throw invalid(lineNumber, "неверная аудитория");
                    if (!loaded.isEmpty()) {
                        var previous = loaded.getLast();
                        if (previous.roomId() != roomId) throw invalid(lineNumber, "в серии должна быть одна аудитория");
                        if (!time.isAfter(previous.measuredAt())) throw invalid(lineNumber, "время должно возрастать");
                    }
                    int capacity = capacityForRoom.applyAsInt(roomId);
                    if (seats < 0 || seats > capacity) throw invalid(lineNumber, "число занятых мест вне вместимости");
                    loaded.add(new Count(time, roomId, seats, capacity));
                } catch (DateTimeParseException | NumberFormatException ex) {
                    throw invalid(lineNumber, "неверный формат времени или числа");
                }
            }
        }
        if (loaded.isEmpty()) throw new IllegalArgumentException("Сценарий не содержит отсчетов");
        records = List.copyOf(loaded);
    }

    private static byte[] randomKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return key;
    }

    private static IllegalArgumentException invalid(int line, String reason) {
        return new IllegalArgumentException("Сценарий, строка " + line + ": " + reason);
    }

    @Override public int size() { return records.size(); }
    @Override public SourceMeasurement metadata(int index) {
        var record = records.get(index);
        return new SourceMeasurement(record.measuredAt(), record.roomId(),
                record.occupiedSeats() * 100.0 / record.capacity());
    }
    @Override public SourceMeasurement read(int index) {
        var record = records.get(index);
        long sequence = index + 1L;
        var packet = controller.sample(sequence, record.measuredAt(), record.roomId(),
                record.occupiedSeats(), record.capacity());
        return receiver.verify(packet, sequence);
    }
}
