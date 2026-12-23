package srctracer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Text traces as lists of elements, without the end marker E. */
final class TraceElements {

    /** An upper-case letter, followed by a lower-case hex number for calls, catches and array dimensions. */
    private static final Pattern ELEMENT = Pattern.compile("[A-Z][0-9a-f]*");

    private TraceElements() {
    }

    static List<String> split(String trace) {
        List<String> elements = new ArrayList<>();
        Matcher element = ELEMENT.matcher(trace);
        while (element.find()) {
            if (!element.group().equals("E")) elements.add(element.group());
        }
        return elements;
    }

    /**
     * Number of nodes (without the root) of the prefix tree of the traces. In sorted order, each trace adds the
     * elements after the prefix it shares with its predecessor.
     */
    static int prefixTreeNodes(List<List<String>> traces) {
        List<List<String>> sorted = new ArrayList<>(traces);
        Collections.sort(sorted, TraceElements::compare);
        int nodes = 0;
        List<String> previous = List.of();
        for (List<String> trace : sorted) {
            nodes += trace.size() - commonPrefix(previous, trace);
            previous = trace;
        }
        return nodes;
    }

    private static int compare(List<String> a, List<String> b) {
        int prefix = commonPrefix(a, b);
        if (prefix == a.size() || prefix == b.size()) return Integer.compare(a.size(), b.size());
        return a.get(prefix).compareTo(b.get(prefix));
    }

    private static int commonPrefix(List<String> a, List<String> b) {
        int i = 0;
        while (i < a.size() && i < b.size() && a.get(i).equals(b.get(i))) i++;
        return i;
    }
}
