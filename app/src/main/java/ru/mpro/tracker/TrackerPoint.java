package ru.mpro.tracker;

public final class TrackerPoint {
    public final long id;
    public final long timestamp;
    public final double latitude;
    public final double longitude;
    public final int rssi;

    public TrackerPoint(long id, long timestamp, double latitude, double longitude, int rssi) {
        this.id = id;
        this.timestamp = timestamp;
        this.latitude = latitude;
        this.longitude = longitude;
        this.rssi = rssi;
    }
}
