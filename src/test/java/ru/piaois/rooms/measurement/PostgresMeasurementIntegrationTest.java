package ru.piaois.rooms.measurement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import ru.piaois.rooms.storage.Database;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.ThreadLocalRandom;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="ROOM_DB_INTEGRATION",matches="true")
class PostgresMeasurementIntegrationTest {
    @Test void encryptedMeasurementSurvivesNewConnectionAndRejectsTampering() throws Exception {
        Database db=new Database();long id=2_000_000_000L+ThreadLocalRandom.current().nextInt(1_000_000);
        try(var c=db.open();var s=c.prepareStatement("INSERT INTO room(id,name,capacity,active) VALUES (?,'integration-measurement',20,true)")){s.setLong(1,id);s.executeUpdate();}
        try {
            String key=Base64.getEncoder().encodeToString(new byte[32]);
            var repository=new MeasurementRepository(db,key);
            var expected=new Measurement(1,id,Instant.parse("2030-01-01T10:00:00.123456789Z"),0,50,50,25);
            var settings=new AcquisitionSettings(500,1,20,3);
            repository.add(expected,settings);
            assertEquals(settings,new MeasurementRepository(db,key).lastSettings(id));
            assertEquals(expected,new MeasurementRepository(db,key).recent(id,10).getFirst());
            byte[] wrong=new byte[32];wrong[0]=1;
            assertThrows(IllegalStateException.class,()->new MeasurementRepository(db,Base64.getEncoder().encodeToString(wrong)).recent(id,10));
            try(var c=db.open();var s=c.prepareStatement("UPDATE measurement SET encrypted_values=set_byte(encrypted_values, 15, get_byte(encrypted_values,15) # 1) WHERE room_id=?")){s.setLong(1,id);assertEquals(1,s.executeUpdate());}
            assertThrows(IllegalStateException.class,()->repository.recent(id,10));
        } finally {
            try(var c=db.open();var m=c.prepareStatement("DELETE FROM measurement WHERE room_id=?");var r=c.prepareStatement("DELETE FROM room WHERE id=?")){m.setLong(1,id);m.executeUpdate();r.setLong(1,id);r.executeUpdate();}
        }
    }
}
