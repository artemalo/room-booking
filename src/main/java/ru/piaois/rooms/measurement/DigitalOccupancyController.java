package ru.piaois.rooms.measurement;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;

/** Учебная модель цифрового контроллера: цифровой отсчет мест -> процент и метка целостности. */
public final class DigitalOccupancyController {
    public record Packet(long sequence, Instant measuredAt, long roomId, int occupiedSeats,
                         int capacity, double occupancyPercent, byte[] tag) {
        public Packet { tag = tag.clone(); }
        @Override public byte[] tag() { return tag.clone(); }
    }

    private final byte[] key;

    public DigitalOccupancyController(byte[] key) {
        if (key == null || key.length < 32) throw new IllegalArgumentException("Ключ модели должен содержать не менее 32 байт");
        this.key = key.clone();
    }

    public Packet sample(long sequence, Instant measuredAt, long roomId, int occupiedSeats, int capacity) {
        if (sequence < 1 || measuredAt == null || roomId < 1 || capacity < 1
                || occupiedSeats < 0 || occupiedSeats > capacity) {
            throw new IllegalArgumentException("Некорректный цифровой отсчет занятых мест");
        }
        double percent = occupiedSeats * 100.0 / capacity;
        byte[] tag = sign(sequence, measuredAt, roomId, occupiedSeats, capacity, percent);
        return new Packet(sequence, measuredAt, roomId, occupiedSeats, capacity, percent, tag);
    }

    public SourceMeasurement verify(Packet packet, long expectedSequence) {
        if (packet == null || packet.sequence() != expectedSequence || packet.measuredAt() == null
                || packet.roomId() < 1 || packet.capacity() < 1 || packet.occupiedSeats() < 0
                || packet.occupiedSeats() > packet.capacity()
                || !Double.isFinite(packet.occupancyPercent())
                || !MessageDigest.isEqual(packet.tag(), sign(packet.sequence(), packet.measuredAt(),
                packet.roomId(), packet.occupiedSeats(), packet.capacity(), packet.occupancyPercent()))) {
            throw new IllegalStateException("Отсчет не прошел проверку целостности");
        }
        return new SourceMeasurement(packet.measuredAt(), packet.roomId(), packet.occupancyPercent());
    }

    private byte[] sign(long sequence, Instant measuredAt, long roomId, int occupiedSeats,
                        int capacity, double percent) {
        String message = sequence + "|" + measuredAt + "|" + roomId + "|" + occupiedSeats
                + "|" + capacity + "|" + Double.toString(percent);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC недоступен", ex);
        }
    }
}
