package com.pcapplayer.playback;

import com.pcapplayer.playback.model.ItemRequest;
import com.pcapplayer.playback.model.Target;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Splitting a run into batches, and spreading a batch's ports. */
class BatchPlanTest {

    private static ItemRequest item(String id, String host, int port) {
        return new ItemRequest(id, new Target(host, port), 0);
    }

    @Test
    void consecutiveBatchesTheLastSmaller() {
        List<ItemRequest> items = List.of(item("a", "h", 1), item("b", "h", 2), item("c", "h", 3), item("d", "h", 4), item("e", "h", 5));

        List<List<ItemRequest>> batches = BatchPlan.split(items, 2);

        assertEquals(List.of(List.of(items.get(0), items.get(1)), List.of(items.get(2), items.get(3)), List.of(items.get(4))), batches);
        assertEquals(1, BatchPlan.split(items, 10).size());
        assertEquals(5, BatchPlan.split(items, 1).size());
    }

    @Test
    void aRepeatedTargetGetsTheNextFreePort() {
        ItemRequest first = item("a", "10.0.0.1", 5000);
        List<ItemRequest> spread = BatchPlan.spreadPorts(List.of(first, item("b", "10.0.0.1", 5000), item("c", "10.0.0.1", 5001),
                item("d", "10.0.0.2", 5000), item("e", "10.0.0.1", 5000)));

        assertSame(first, spread.get(0), "the first keeps its target");
        assertEquals(List.of(5000, 5001, 5002, 5000, 5003), spread.stream().map(request -> request.target().port()).toList());
        assertEquals("b", spread.get(1).recordId());
    }

    @Test
    void hostsCompareWithoutCaseAndListeningTargetsHaveNoHost() {
        List<ItemRequest> spread = BatchPlan.spreadPorts(List.of(item("a", "Radar.local", 7000), item("b", "radar.local ", 7000),
                item("c", null, 7000), item("d", null, 7000)));

        assertEquals(List.of(7000, 7001, 7000, 7001), spread.stream().map(request -> request.target().port()).toList());
    }

    @Test
    void portsRunOutAt65535() {
        assertEquals("INVALID_TARGET", assertThrows(ReplayFailure.class,
                () -> BatchPlan.spreadPorts(List.of(item("a", "h", 65_535), item("b", "h", 65_535)))).code());
    }
}
