import io.github.okaidev.pickupcode.RecordText;

/**
 * Pure-JVM tests for record display rules:
 * meta line dedup and effective event time.
 */
public class RecordTextTest {

    static int pass = 0;
    static int fail = 0;

    static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("PASS  " + name);
        } else {
            fail++;
            System.out.println("FAIL  " + name + (detail == null ? "" : "  -> " + detail));
        }
    }

    public static void main(String[] args) {
        metaLineTests();
        effectiveTimeTests();
        System.out.println("--------------------------------");
        System.out.println("RecordTextTest: PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }

    static void metaLineTests() {
        String source = "\u83dc\u9e1f\u9a7f\u7ad9";
        String store = "\u4e1c\u8425\u5e97";
        String full = "\u83dc\u9e1f\u9a7f\u7ad9(\u4e1c\u8425\u5e97)";
        String locker = "\u4e30\u5de2\u5feb\u9012\u67dc";
        String time = "12-20 21:30";

        check("normal", (source + " \u00b7 " + store + " \u00b7 " + time).equals(
                RecordText.metaLine(source, store, time)), null);

        check("place contains source", (full + " \u00b7 " + time).equals(
                RecordText.metaLine(source, full, time)),
                RecordText.metaLine(source, full, time));

        check("same source and place", (locker + " \u00b7 " + time).equals(
                RecordText.metaLine(locker, locker, time)),
                RecordText.metaLine(locker, locker, time));

        check("empty source", ("\u2014 \u00b7 " + store + " \u00b7 " + time).equals(
                RecordText.metaLine("", store, time)),
                RecordText.metaLine("", store, time));

        check("null source", ("\u2014 \u00b7 " + store + " \u00b7 " + time).equals(
                RecordText.metaLine(null, store, time)),
                RecordText.metaLine(null, store, time));

        check("dash source not hidden", "\u2014 \u00b7 \u2014\u5e97 \u00b7 12-20 21:30".equals(
                RecordText.metaLine("\u2014", "\u2014\u5e97", time)),
                RecordText.metaLine("\u2014", "\u2014\u5e97", time));

        check("empty place", (source + " \u00b7 \u2014 \u00b7 " + time).equals(
                RecordText.metaLine(source, "", time)),
                RecordText.metaLine(source, "", time));

        check("dash place", (source + " \u00b7 \u2014 \u00b7 " + time).equals(
                RecordText.metaLine(source, "\u2014", time)),
                RecordText.metaLine(source, "\u2014", time));

        check("trim", (full + " \u00b7 " + time).equals(
                RecordText.metaLine(" " + source + " ", " " + full + " ", " " + time + " ")),
                RecordText.metaLine(" " + source + " ", " " + full + " ", " " + time + " "));
    }

    static void effectiveTimeTests() {
        check("event time wins", RecordText.effectiveTime(1000L, 5000L) == 1000L,
                String.valueOf(RecordText.effectiveTime(1000L, 5000L)));
        check("zero falls back to now", RecordText.effectiveTime(0L, 5000L) == 5000L,
                String.valueOf(RecordText.effectiveTime(0L, 5000L)));
        check("negative falls back to now", RecordText.effectiveTime(-1L, 5000L) == 5000L,
                String.valueOf(RecordText.effectiveTime(-1L, 5000L)));
        check("future clamped to now", RecordText.effectiveTime(9000L, 5000L) == 5000L,
                String.valueOf(RecordText.effectiveTime(9000L, 5000L)));
    }
}
