package com.pcapplayer.recordManagement.model;

/**
 * Where a record of an event was played.
 *
 * @param host null for a TCP client record (it listens on the port)
 */
public record EventTarget(String host, int port) {
}
