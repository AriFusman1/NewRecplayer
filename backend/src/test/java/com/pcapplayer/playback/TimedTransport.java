package com.pcapplayer.playback;

import com.pcapplayer.playback.transport.Transport;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Keeps every sent one-byte message and when it was sent ({@link System#nanoTime()}). */
final class TimedTransport implements Transport {

    final List<Integer> sent = new CopyOnWriteArrayList<>();
    final List<Long> sentAt = new CopyOnWriteArrayList<>();

    @Override
    public void open(Control control) {
    }

    @Override
    public boolean send(byte[] data, Control control) {
        sentAt.add(System.nanoTime());
        sent.add((int) data[0]);
        return true;
    }

    @Override
    public void closeConnection() {
    }

    @Override
    public void reopen(Control control) {
    }

    @Override
    public boolean waitsForPeer() {
        return false;
    }

    @Override
    public void close() {
    }

    List<Integer> order() {
        return List.copyOf(sent);
    }
}
