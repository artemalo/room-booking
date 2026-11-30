package ru.piaois.rooms.measurement;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.Base64;
import static org.junit.jupiter.api.Assertions.*;

class MeasurementCipherTest {
    private final String key = Base64.getEncoder().encodeToString(new byte[32]);
    private final Measurement value = new Measurement(2, 1, Instant.parse("2026-10-15T09:00:01Z"), 1, 10.2, 10, 5);

    @Test void roundTripWithDifferentNonceForEachWrite() {
        var cipher = new MeasurementCipher(key);
        byte[] a = cipher.encrypt(value), b = cipher.encrypt(value);
        assertFalse(java.util.Arrays.equals(a, b));
        assertEquals(value, cipher.decrypt(value.sequence(), value.roomId(), value.measuredAt(), value.elapsedSeconds(), a));
    }

    @Test void wrongKeyModifiedCiphertextAndMetadataAreRejected() {
        var cipher = new MeasurementCipher(key);
        byte[] bytes = cipher.encrypt(value);
        byte[] wrongKey = new byte[32]; wrongKey[0] = 1;
        var other = new MeasurementCipher(Base64.getEncoder().encodeToString(wrongKey));
        assertThrows(IllegalStateException.class, () -> other.decrypt(2, 1, value.measuredAt(), 1, bytes));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(3, 1, value.measuredAt(), 1, bytes));
        bytes[bytes.length - 1] ^= 1;
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(2, 1, value.measuredAt(), 1, bytes));
    }

    @Test void invalidKeyIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new MeasurementCipher(""));
        assertThrows(IllegalArgumentException.class, () -> new MeasurementCipher("not base64"));
    }

    @Test void changedProcessingSettingsAreRejected() {
        var cipher=new MeasurementCipher(key);
        var settings=new AcquisitionSettings(500,1,20,3);
        var bytes=cipher.encrypt(value,settings);
        assertEquals(value,cipher.decrypt(2,1,value.measuredAt(),1,bytes,settings));
        assertThrows(IllegalStateException.class,()->cipher.decrypt(2,1,value.measuredAt(),1,bytes,AcquisitionSettings.defaults()));
    }

    @Test void preservesNanosecondsAcrossPostgresTimestampPrecision() {
        var time = Instant.parse("2026-10-15T09:00:01.123456789Z");
        var exact = new Measurement(2, 1, time, 1, 10.2, 10, 5);
        var cipher = new MeasurementCipher(key);
        byte[] encrypted = cipher.encrypt(exact);
        assertEquals(exact, cipher.decrypt(2, 1, time.truncatedTo(java.time.temporal.ChronoUnit.MICROS), 1, encrypted));
    }
}
