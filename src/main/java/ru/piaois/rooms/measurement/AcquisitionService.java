package ru.piaois.rooms.measurement;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

@Service
public class AcquisitionService {
    private static final Logger LOG = LoggerFactory.getLogger(AcquisitionService.class);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("measurement-sampler").factory());
    private final MeasurementSource source;
    private final String sourceName;
    private AcquisitionSettings settings = AcquisitionSettings.defaults();
    private Quantizer quantizer;
    private MovingAverage average;
    private BoundedBuffer<Measurement> buffer;
    private ScheduledFuture<?> task;
    private boolean running;
    private long generation;
    private int generated;
    private String error;
    private ru.piaois.rooms.booking.BookingService bookings;
    private MeasurementRepository repository;
    private final java.util.function.LongSupplier nanoTime;
    private final java.time.Clock clock;
    private long lastReceivedNanos;
    private Instant receivedAt;
    private int freshCount;
    public enum Presence { NO_DATA, WARMING_UP, ABSENT, PRESENT }
    public record Current(Instant demoTime, long roomId, Instant measuredAt, Instant receivedAt,
                          Double average, Presence state, int freshCount) {}
    public synchronized Current current() {
        Measurement last = buffer.snapshot().isEmpty() ? null : buffer.snapshot().getLast();
        Presence state = !running || receivedAt==null || nanoTime.getAsLong()-lastReceivedNanos > TimeUnit.SECONDS.toNanos(5)
            ? Presence.NO_DATA : freshCount<3 ? Presence.WARMING_UP : last.filteredValue()<=5 ? Presence.ABSENT : Presence.PRESENT;
        return new Current(generated==0 ? source.metadata(0).measuredAt() : source.metadata(generated-1).measuredAt(),
            source.metadata(0).roomId(), last==null?null:last.measuredAt(),receivedAt,last==null?null:last.filteredValue(),state,freshCount);
    }

    @Autowired
    public AcquisitionService(@Value("${measurements.source}") Resource resource, ru.piaois.rooms.booking.BookingService bookings,
                              ObjectProvider<ru.piaois.rooms.storage.Database> databases,
                              @Value("${MEASUREMENT_KEY:}") String key) throws IOException {
        this(loadSource(resource, bookings), resource.getFilename(), System::nanoTime, java.time.Clock.systemUTC(), bookings);
        var database = databases.getIfAvailable();
        if (database != null) {
            repository = new MeasurementRepository(database, key);
            AcquisitionSettings savedSettings = repository.lastSettings(source.metadata(0).roomId());
            if (savedSettings != null) { settings = savedSettings; resetState(); }
            List<Measurement> history = repository.recent(source.metadata(0).roomId(), settings.bufferCapacity());
            for (Measurement item : history) buffer.add(item);
            if (!history.isEmpty()) {
                long sequence = history.getLast().sequence();
                if (sequence < 1 || sequence > source.size()
                        || !history.getLast().measuredAt().equals(source.metadata((int) sequence - 1).measuredAt()))
                    throw new IllegalStateException("Сохраненная история не соответствует текущему сценарию");
                generated = Math.toIntExact(sequence);
            }
        }
    }

    private static MeasurementSource loadSource(Resource resource, ru.piaois.rooms.booking.BookingService bookings) throws IOException {
        String content;
        try (var input = resource.getInputStream()) { content = new String(input.readAllBytes(), StandardCharsets.UTF_8); }
        if (content.replace("\uFEFF", "").startsWith("measuredAt,roomId,occupiedSeats")) {
            var capacities=new java.util.HashMap<Long,Integer>();
            return new SeatCountSource(new StringReader(content), roomId -> capacities.computeIfAbsent(roomId,bookings::roomCapacity));
        }
        return new CsvMeasurementSource(new StringReader(content));
    }

    public AcquisitionService(MeasurementSource source, String sourceName) {
        this(source, sourceName, System::nanoTime, java.time.Clock.systemUTC());
    }
    public AcquisitionService(MeasurementSource source, String sourceName, java.util.function.LongSupplier nanoTime, java.time.Clock clock) {
        this(source,sourceName,nanoTime,clock,null);
    }
    public AcquisitionService(MeasurementSource source, String sourceName, java.util.function.LongSupplier nanoTime, java.time.Clock clock, ru.piaois.rooms.booking.BookingService bookings) {
        this.bookings=bookings;
        if(bookings!=null && !bookings.hasRoom(source.metadata(0).roomId()))throw new IllegalArgumentException("Неизвестная аудитория в CSV");
        this.nanoTime=nanoTime; this.clock=clock;
        this.source = java.util.Objects.requireNonNull(source);
        this.sourceName = sourceName;
        resetState();
    }

    public synchronized Snapshot snapshot() {
        List<Measurement> measurements = buffer.snapshot();
        return new Snapshot(running, generated == source.size(), settings, generated, measurements.size(),
                generated - measurements.size(), source.size(), sourceName, source.metadata(0).roomId(),
                source.metadata(0).measuredAt(), error, measurements);
    }

    public synchronized Snapshot configure(AcquisitionSettings replacement) {
        requireStopped();
        if (repository != null && generated > 0) throw new IllegalStateException("Сначала сбросьте серию измерений");
        settings = java.util.Objects.requireNonNull(replacement);
        resetState();
        if (repository == null && bookings!=null) bookings.resetDemo();
        return snapshot();
    }

    public synchronized Snapshot start() {
        if (generated == source.size()) throw new IllegalStateException("Файл прочитан. Очистите серию, чтобы повторить чтение");
        if (!running) {
            error = null;
            average = new MovingAverage(settings.averagingWindow());
            freshCount=0; receivedAt=null;
            running = true;
            long token = ++generation;
            task = scheduler.scheduleAtFixedRate(() -> tick(token), 0, settings.samplePeriodMs(), TimeUnit.MILLISECONDS);
        }
        return snapshot();
    }

    public synchronized Snapshot stop() {
        running = false;
        generation++;
        if (task != null) task.cancel(false);
        task = null;
        return snapshot();
    }

    public synchronized Snapshot reset() {
        requireStopped();
        if (repository != null) repository.clear(source.metadata(0).roomId());
        resetState();
        if (repository == null && bookings!=null) bookings.resetDemo();
        return snapshot();
    }

    public synchronized Snapshot readNext(int count) {
        requireStopped();
        if (count < 1 || count > 10000) throw new IllegalArgumentException("Количество записей должно быть от 1 до 10000");
        for (int i = 0; i < count && generated < source.size(); i++) sample();
        return snapshot();
    }

    private synchronized void tick(long token) {
        // Старый ожидающий вызов не должен попасть в новую сессию после stop/start.
        if (!running || token != generation) return;
        try {
            sample();
            if (generated == source.size()) stop();
        } catch (RuntimeException ex) {
            stop();
            error = "Сбор остановлен из-за ошибки обработки";
            LOG.error("Sampling failed", ex);
        }
    }

    private void sample() {
        long now=nanoTime.getAsLong();
        boolean stale = receivedAt!=null && now-lastReceivedNanos > TimeUnit.SECONDS.toNanos(5);
        MovingAverage nextAverage = stale ? new MovingAverage(settings.averagingWindow()) : average.copy();
        SourceMeasurement input = source.read(generated);
        double elapsedSeconds = Duration.between(source.metadata(0).measuredAt(), input.measuredAt()).toMillis() / 1000.0;
        double rawValue = quantizer.apply(input.occupancyPercent());
        double filteredValue = nextAverage.accept(rawValue);
        Measurement measurement = new Measurement(generated + 1L, input.roomId(), input.measuredAt(), elapsedSeconds,
                input.occupancyPercent(), rawValue, filteredValue);
        if (repository != null) repository.add(measurement,settings);
        average = nextAverage;
        if (stale) freshCount=0;
        buffer.add(measurement);
        generated++;
        freshCount++; lastReceivedNanos=now; receivedAt=clock.instant();
    }

    private void resetState() {
        quantizer = new Quantizer(settings.quantumPercent());
        average = new MovingAverage(settings.averagingWindow());
        buffer = new BoundedBuffer<>(settings.bufferCapacity());
        generated = 0;
        freshCount=0; receivedAt=null;
        error = null;
    }

    private void requireStopped() {
        if (running) throw new IllegalStateException("Сначала остановите сбор данных");
    }

    @PreDestroy
    public synchronized void close() {
        stop();
        scheduler.shutdownNow();
    }

    public record Snapshot(boolean running, boolean completed, AcquisitionSettings settings, long generated,
                           int retained, long overwritten, int totalRecords, String sourceName, long roomId,
                           Instant startedAt, String error, List<Measurement> measurements) {}
}
