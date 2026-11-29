package com.pcapplayer.icd.analysis;

import com.pcapplayer.icd.decode.DecodedMessage;

/** Counts the messages that decoded and their bytes (header included). */
final class DecodedBytesAnalyzer implements MessageAnalyzer {

    private long messages;
    private long bytes;

    @Override
    public void onMessage(DecodedMessage message) {
        messages++;
        bytes += message.length();
    }

    long messages() {
        return messages;
    }

    long bytes() {
        return bytes;
    }
}
