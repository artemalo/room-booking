package ru.piaois.rooms.measurement;

public interface MeasurementSource {
    int size();
    SourceMeasurement read(int index);
    default SourceMeasurement metadata(int index) { return read(index); }
}
