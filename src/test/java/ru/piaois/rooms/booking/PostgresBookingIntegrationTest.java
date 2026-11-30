package ru.piaois.rooms.booking;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import ru.piaois.rooms.storage.Database;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Запускается явно с ROOM_DB_INTEGRATION=true и настройками отдельной тестовой БД. */
@EnabledIfEnvironmentVariable(named="ROOM_DB_INTEGRATION",matches="true")
class PostgresBookingIntegrationTest {
    @Test void concurrentBookingCannotReserveSameRoomTwice() throws Exception {
        Database db=new Database(); new DemoUsers(Optional.of(db)); JdbcBookingStore store=new JdbcBookingStore(db);
        long id=1_000_000_000L+ThreadLocalRandom.current().nextInt(1_000_000);
        try(var c=db.open();var s=c.prepareStatement("INSERT INTO room(id,name,capacity,active) VALUES (?,'integration',20,true)")){s.setLong(1,id);s.executeUpdate();}
        var executor=Executors.newFixedThreadPool(2);
        try {
            var ready=new CountDownLatch(2);var start=new CountDownLatch(1);
            var req=new BookingService.BookingRequest(id,Instant.parse("2030-01-01T10:00:00Z"),Instant.parse("2030-01-01T11:00:00Z"),5,"Тест");
            Callable<Boolean> call=()->{ready.countDown();start.await();try{store.create(new DemoUsers.User(2,"member",DemoUsers.Role.MEMBER),req);return true;}catch(IllegalStateException e){if(!"Интервал уже занят".equals(e.getMessage()))throw e;return false;}};
            var a=executor.submit(call);var b=executor.submit(call);assertTrue(ready.await(10,TimeUnit.SECONDS));start.countDown();assertNotEquals(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            try(var c=db.open();var b=c.prepareStatement("DELETE FROM booking WHERE room_id=?");var r=c.prepareStatement("DELETE FROM room WHERE id=?")){b.setLong(1,id);b.executeUpdate();r.setLong(1,id);r.executeUpdate();}
        }
    }
}
