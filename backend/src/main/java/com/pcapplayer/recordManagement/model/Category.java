package com.pcapplayer.recordManagement.model;

import com.pcapplayer.pcapProcessing.script.EConnectionMode;

import java.util.List;

/**
 * A record category; its connection mode is fixed at creation.
 *
 * @param icdId   the ICD its records' messages follow, or null (records then play without decoding)
 * @param sensors the archive sensors that belong to it, as "server:port" (e.g. {@code paz-opr03:5001}); a sensor
 *                belongs to at most one category
 */
public record Category(String id, String name, EConnectionMode mode, long createdAtMs, String icdId, List<String> sensors) {

    public Category {
        sensors = sensors == null ? List.of() : List.copyOf(sensors);
    }

    /** Without archive sensors. */
    public Category(String id, String name, EConnectionMode mode, long createdAtMs, String icdId) {
        this(id, name, mode, createdAtMs, icdId, List.of());
    }

    public Category withSensors(List<String> newSensors) {
        return new Category(id, name, mode, createdAtMs, icdId, newSensors);
    }
}
