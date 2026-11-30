package ru.piaois.rooms.measurement;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;

/** Шифрует значения и проверяет неизменность записи, включая ее метаданные. */
public final class MeasurementCipher {
    private static final int NONCE_BYTES = 12;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public MeasurementCipher(String base64Key) {
        byte[] decoded;
        try { decoded = Base64.getDecoder().decode(base64Key); }
        catch (RuntimeException ex) { throw new IllegalArgumentException("MEASUREMENT_KEY должен содержать ключ AES-256 в Base64", ex); }
        if (decoded.length != 32) throw new IllegalArgumentException("MEASUREMENT_KEY должен содержать 32 байта");
        this.key = new SecretKeySpec(decoded, "AES");
        java.util.Arrays.fill(decoded, (byte) 0);
    }

    private static byte[] associatedData(long sequence, long roomId, Instant time, double elapsed) {
        // PostgreSQL timestamptz stores microseconds; keep full nanos inside ciphertext.
        time = time.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        return ByteBuffer.allocate(36).putLong(sequence).putLong(roomId).putLong(time.getEpochSecond())
                .putInt(time.getNano()).putDouble(elapsed).array();
    }

    public byte[] encrypt(Measurement measurement) {
        return encrypt(measurement, AcquisitionSettings.defaults());
    }
    public byte[] encrypt(Measurement measurement, AcquisitionSettings settings) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(associatedData(measurement.sequence(), measurement.roomId(), measurement.measuredAt(), measurement.elapsedSeconds()));
            cipher.updateAAD(settingsData(settings));
            byte[] values = ByteBuffer.allocate(28).putDouble(measurement.sourceValue()).putDouble(measurement.rawValue())
                    .putDouble(measurement.filteredValue()).putInt(measurement.measuredAt().getNano()).array();
            byte[] encrypted = cipher.doFinal(values);
            return ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
        } catch (GeneralSecurityException ex) { throw new IllegalStateException("Не удалось зашифровать измерение", ex); }
    }

    public Measurement decrypt(long sequence, long roomId, Instant time, double elapsed, byte[] encrypted) {
        return decrypt(sequence,roomId,time,elapsed,encrypted,AcquisitionSettings.defaults());
    }
    public Measurement decrypt(long sequence, long roomId, Instant time, double elapsed, byte[] encrypted, AcquisitionSettings settings) {
        if (encrypted == null || encrypted.length != NONCE_BYTES + 28 + 16) throw new IllegalStateException("Поврежденная запись измерения");
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, encrypted, 0, NONCE_BYTES));
            cipher.updateAAD(associatedData(sequence, roomId, time, elapsed));
            cipher.updateAAD(settingsData(settings));
            byte[] plaintext = cipher.doFinal(encrypted, NONCE_BYTES, encrypted.length - NONCE_BYTES);
            ByteBuffer values = ByteBuffer.wrap(plaintext);
            double source = values.getDouble(), raw = values.getDouble(), filtered = values.getDouble();
            int nanos = values.getInt();
            if (nanos < 0 || nanos >= 1_000_000_000) throw new IllegalStateException("Поврежденное время измерения");
            Instant exactTime = Instant.ofEpochSecond(time.getEpochSecond(), nanos);
            if (!exactTime.truncatedTo(java.time.temporal.ChronoUnit.MICROS).equals(time.truncatedTo(java.time.temporal.ChronoUnit.MICROS)))
                throw new IllegalStateException("Поврежденное время измерения");
            return new Measurement(sequence, roomId, exactTime, elapsed, source, raw, filtered);
        } catch (GeneralSecurityException ex) { throw new IllegalStateException("Не удалось проверить или расшифровать измерение", ex); }
    }
    private static byte[] settingsData(AcquisitionSettings s) {
        return ByteBuffer.allocate(24).putLong(s.samplePeriodMs()).putDouble(s.quantumPercent()).putInt(s.bufferCapacity()).putInt(s.averagingWindow()).array();
    }
}
