package ru.piaois.rooms.measurement;

import ru.piaois.rooms.storage.Database;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Хранение обработанных измерений; значения защищены до записи в БД. */
public final class MeasurementRepository {
    private final Database database;
    private final MeasurementCipher cipher;

    public MeasurementRepository(Database database, String key) {
        this.database = database;
        this.cipher = new MeasurementCipher(key);
    }

    public void add(Measurement value, AcquisitionSettings settings) {
        byte[] encrypted = cipher.encrypt(value,settings);
        try (var connection = database.open(); var stmt = connection.prepareStatement(
                "INSERT INTO measurement (room_id, sequence, measured_at, elapsed_seconds, encrypted_values, sample_period_ms, quantum_percent, buffer_capacity, averaging_window) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            stmt.setLong(1, value.roomId()); stmt.setLong(2, value.sequence());
            stmt.setTimestamp(3, Timestamp.from(value.measuredAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS))); stmt.setDouble(4, value.elapsedSeconds()); stmt.setBytes(5, encrypted);
            stmt.setLong(6,settings.samplePeriodMs()); stmt.setDouble(7,settings.quantumPercent());
            stmt.setInt(8,settings.bufferCapacity()); stmt.setInt(9,settings.averagingWindow());
            stmt.executeUpdate();
        } catch (SQLException ex) { throw new IllegalStateException("Не удалось сохранить измерение", ex); }
    }

    public AcquisitionSettings lastSettings(long roomId) {
        try (var connection=database.open(); var stmt=connection.prepareStatement("SELECT sample_period_ms,quantum_percent,buffer_capacity,averaging_window FROM measurement WHERE room_id=? ORDER BY id DESC LIMIT 1")) {
            stmt.setLong(1,roomId);
            try(var rows=stmt.executeQuery()) { return rows.next() ? new AcquisitionSettings(rows.getLong(1),rows.getDouble(2),rows.getInt(3),rows.getInt(4)) : null; }
        } catch(SQLException ex) { throw new IllegalStateException("Не удалось прочитать настройки измерения",ex); }
    }

    public List<Measurement> recent(long roomId, int count) {
        try (var connection = database.open(); var stmt = connection.prepareStatement(
                "SELECT sequence, room_id, measured_at, elapsed_seconds, encrypted_values, sample_period_ms, quantum_percent, buffer_capacity, averaging_window FROM measurement WHERE room_id = ? ORDER BY id DESC LIMIT ?")) {
            stmt.setLong(1, roomId); stmt.setInt(2, count);
            var result = new ArrayList<Measurement>();
            try (var rows = stmt.executeQuery()) {
                while (rows.next()) {
                    var settings=new AcquisitionSettings(rows.getLong(6),rows.getDouble(7),rows.getInt(8),rows.getInt(9));
                    result.add(cipher.decrypt(rows.getLong(1), rows.getLong(2), rows.getTimestamp(3).toInstant(), rows.getDouble(4), rows.getBytes(5),settings));
                }
            }
            Collections.reverse(result);
            return result;
        } catch (SQLException ex) { throw new IllegalStateException("Не удалось прочитать измерения", ex); }
    }

    public void clear(long roomId) {
        try (var connection = database.open(); var stmt = connection.prepareStatement("DELETE FROM measurement WHERE room_id = ?")) {
            stmt.setLong(1, roomId); stmt.executeUpdate();
        } catch (SQLException ex) { throw new IllegalStateException("Не удалось очистить измерения", ex); }
    }
}
