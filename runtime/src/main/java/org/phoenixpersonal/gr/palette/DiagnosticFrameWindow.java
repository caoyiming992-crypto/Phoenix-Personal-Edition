package org.phoenixpersonal.gr.palette;

import java.util.Arrays;
import org.json.JSONException;
import org.json.JSONObject;

/** One bounded collection. Sorting and JSON creation occur only when a summary is requested. */
final class DiagnosticFrameWindow {
    static final int LIMIT = 1024;
    private final long[] total = new long[LIMIT];
    private final long[] intervals = new long[LIMIT];
    int received;
    private int validTotals, validIntervals, deadlines, overDeadline, firstDraw;
    private long lostReports;
    private long previousVsync = -1;

    void add(long duration, long vsync, long deadline, boolean first, int skippedReports) {
        if (received >= LIMIT) return;
        received++;
        lostReports += Math.max(0, skippedReports);
        if (first) firstDraw++;
        if (duration >= 0) {
            total[validTotals++] = duration;
            if (deadline > 0) {
                deadlines++;
                if (duration > deadline) overDeadline++;
            }
        }
        // A missing report breaks adjacency. The two surrounding timestamps can span multiple draws.
        if (skippedReports == 0 && previousVsync >= 0 && vsync > previousVsync) {
            intervals[validIntervals++] = vsync - previousVsync;
        }
        previousVsync = vsync;
    }

    JSONObject snapshot() throws JSONException {
        return new JSONObject().put("window_reports", received).put("first_draw_reports", firstDraw)
                .put("listener_reports_dropped", lostReports).put("valid_deadlines", deadlines)
                .put("exceeded_deadline", overDeadline)
                .put("window_total_ms", timing(total, validTotals))
                .put("consecutive_intended_vsync_delta_ms", timing(intervals, validIntervals));
    }

    private static JSONObject timing(long[] values, int count) throws JSONException {
        JSONObject result = new JSONObject().put("n", count);
        if (count == 0) return result.put("p50", JSONObject.NULL).put("p95", JSONObject.NULL);
        long[] sorted = Arrays.copyOf(values, count);
        Arrays.sort(sorted);
        return result.put("p50", sorted[(count * 50 + 99) / 100 - 1] / 1_000_000.0)
                .put("p95", sorted[(count * 95 + 99) / 100 - 1] / 1_000_000.0);
    }
}
