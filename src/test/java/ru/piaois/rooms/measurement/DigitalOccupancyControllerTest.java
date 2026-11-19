package ru.piaois.rooms.measurement;

import org.junit.jupiter.api.Test;
import java.io.StringReader;
import java.time.Instant;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class DigitalOccupancyControllerTest {
    private static byte[] key(byte value) {
        byte[] key = new byte[32]; Arrays.fill(key, value); return key;
    }

    @Test void convertsSeatsAndDetectsChangedPacketOrWrongKey() {
        var controller = new DigitalOccupancyController(key((byte)1));
        var receiver = new DigitalOccupancyController(key((byte)1));
        var wrongReceiver = new DigitalOccupancyController(key((byte)2));
        var time = Instant.parse("2026-10-15T09:00:00Z");
        for (int seats : new int[]{0,1,10,20}) {
            var packet = controller.sample(seats+1, time.plusSeconds(seats), 1, seats, 20);
            assertEquals(seats*5.0, receiver.verify(packet,seats+1).occupancyPercent());
            assertThrows(IllegalStateException.class, () -> wrongReceiver.verify(packet,seats+1));
            assertThrows(IllegalStateException.class, () -> receiver.verify(packet,seats+2));
            var changed = new DigitalOccupancyController.Packet(packet.sequence(),packet.measuredAt(),packet.roomId(),
                    packet.occupiedSeats(),packet.capacity(),packet.occupancyPercent()+5,packet.tag());
            assertThrows(IllegalStateException.class, () -> receiver.verify(changed,seats+1));
        }
        assertThrows(IllegalArgumentException.class, () -> controller.sample(1,time,1,21,20));
        assertThrows(IllegalArgumentException.class, () -> controller.sample(1,time,1,-1,20));
    }

    @Test void scenarioFeedsExistingAverageAndRejectsImpossibleSeatCount() throws Exception {
        String csv="measuredAt,roomId,occupiedSeats\n"
                +"2026-10-15T09:00:00Z,1,0\n"
                +"2026-10-15T09:00:01Z,1,1\n"
                +"2026-10-15T09:00:02Z,1,10\n"
                +"2026-10-15T09:00:03Z,1,20\n";
        var source=new SeatCountSource(new StringReader(csv), id -> 20, key((byte)3));
        try (var service=new AutoCloseableService(source)) {
            var rows=service.service.readNext(4).measurements();
            assertEquals(4,rows.size());
            assertEquals(0,rows.get(0).filteredValue());
            assertEquals(2.5,rows.get(1).filteredValue());
            assertEquals(55.0/3,rows.get(2).filteredValue(),1e-9);
            assertEquals(155.0/3,rows.get(3).filteredValue(),1e-9);
            assertEquals(100,rows.get(3).sourceValue());
            assertEquals(1,rows.get(3).roomId());
        }
        assertThrows(IllegalArgumentException.class, () -> new SeatCountSource(
                new StringReader(csv.replace(",1,20\n",",1,21\n")), id -> 20, key((byte)3)));
    }

    @Test void rejectedPacketDoesNotAdvanceBufferOrFreshness() {
        var controller=new DigitalOccupancyController(key((byte)4));
        var receiver=new DigitalOccupancyController(key((byte)4));
        var time=Instant.parse("2026-10-15T09:00:00Z");
        var good=controller.sample(1,time,1,1,20);
        var bad=new DigitalOccupancyController.Packet(2,time.plusSeconds(1),1,10,20,50,good.tag());
        MeasurementSource source=new MeasurementSource() {
            public int size() { return 2; }
            public SourceMeasurement read(int index) { return receiver.verify(index==0?good:bad,index+1L); }
        };
        try(var service=new AutoCloseableService(source)) {
            assertEquals(1,service.service.readNext(1).generated());
            assertThrows(IllegalStateException.class, () -> service.service.readNext(1));
            var state=service.service.snapshot();
            assertEquals(1,state.generated());
            assertEquals(1,state.retained());
            assertEquals(AcquisitionService.Presence.NO_DATA, service.service.current().state());
        }
    }

    private static class AutoCloseableService implements AutoCloseable {
        final AcquisitionService service;
        AutoCloseableService(MeasurementSource source) { service=new AcquisitionService(source,"occupied-seats.csv"); }
        public void close() { service.close(); }
    }
}
