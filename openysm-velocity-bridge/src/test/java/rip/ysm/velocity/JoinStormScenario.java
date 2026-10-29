package rip.ysm.velocity;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

/** N long-time players join one backend one after another; counts the YSM packets each join costs. */
final class JoinStormScenario {

    record Report(int players, int[] perJoin, int total, int setModelPackets, int actionClears,
                  int companionRequests, int warnings, int taskErrors, List<String> problems) {
        int lastJoin() {
            return perJoin[perJoin.length - 1];
        }

        String line(String label) {
            StringBuilder b = new StringBuilder(String.format("%-4s players=%d  total=%d  setModel=%d  actionClears=%d  companionRequests=%d  warnings=%d  taskErrors=%d%n",
                    label, players, total, setModelPackets, actionClears, companionRequests, warnings, taskErrors));
            b.append("     packets for join #k: ");
            for (int k : new int[]{1, 5, 10, 20, 30, 40}) {
                if (k < perJoin.length) {
                    b.append(String.format("k=%d:%d  ", k, perJoin[k]));
                }
            }
            b.append(String.format("last(k=%d):%d", perJoin.length - 1, lastJoin()));
            return b.toString();
        }
    }

    static Report run(ClassLoader loader, Path dir, int players) throws Exception {
        List<UUID> ids = IntStream.range(0, players).mapToObj(BridgeHarness::idOf).toList();
        BridgeHarness.writePersistedStates(dir, ids);
        BridgeHarness harness = new BridgeHarness(loader, dir, "lobby");
        try {
            Thread.sleep(1500L); // let the asynchronous first model-index load finish: steady state
            int[] perJoin = new int[players];
            for (int k = 0; k < players; k++) {
                int before = harness.counters.ysmTotal;
                harness.join(k, "lobby");
                harness.advance(8000L);
                perJoin[k] = harness.counters.ysmTotal - before;
            }
            synchronized (harness.counters) {
                return new Report(players, perJoin, harness.counters.ysmTotal,
                        harness.counters.count(BridgeProtocol.S2C_SET_MODEL), harness.counters.actionClears,
                        harness.counters.companionRequests, harness.counters.warnings.size(), harness.counters.taskErrors.size(),
                        List.copyOf(harness.counters.warnings));
            }
        } finally {
            harness.shutdown();
        }
    }
}
