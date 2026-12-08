package com.gas.gas.service;

/** An optional read permission: denied is distinct from an explicitly granted ALL (null station). */
public record StationReadScope(boolean allowed, Long station) {
    public StationReadScope {
        if ((!allowed && station != null) || (station != null && station <= 0))
            throw new IllegalArgumentException("Invalid station scope");
    }
    public static StationReadScope granted(Long station) { return new StationReadScope(true, station); }
    public static StationReadScope denied() { return new StationReadScope(false, null); }
    public boolean includes(Long selected) { return allowed && (selected == null || station == null || station.equals(selected)); }
    public Long effective(Long selected) {
        if (!includes(selected)) throw new IllegalArgumentException("Station outside granted scope");
        return station != null ? station : selected;
    }
}
