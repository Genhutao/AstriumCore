// Appended to the original-codec replay helper. The 1.18 command
// serializer rebuilds the graph in breadth-first order. Compare complete
// node payloads and edges after numbering both graphs the same way.
final class StockCommands {
    private record Entry(int flags, int[] children, int redirect, String data) {}
    private record Node(int flags, java.util.List<Integer> children, int redirect, String data) {}

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("invalid 1.18 command graph");
    }

    private static int number(java.util.List<Integer> order, int[] mapped, int source) {
        check(source >= 0 && source < mapped.length);
        if (mapped[source] < 0) {
            mapped[source] = order.size();
            order.add(source);
        }
        return mapped[source];
    }

    private static java.util.List<Node> graph(py input) throws Exception {
        var parse = ry.class.getDeclaredMethod("b", py.class);
        parse.setAccessible(true);
        int count = input.j();
        check(count > 0 && count <= 131072);
        var entries = new Entry[count];
        for (int n = 0; n < count; n++) {
            int start = input.readerIndex();
            parse.invoke(null, input);
            int end = input.readerIndex();
            input.readerIndex(start);
            int flags = input.readUnsignedByte();
            int size = input.j();
            check(size >= 0 && size <= count && size <= end - input.readerIndex());
            int[] children = new int[size];
            for (int i = 0; i < size; i++) children[i] = input.j();
            int redirect = (flags & 8) == 0 ? -1 : input.j();
            check(redirect >= 0 || (flags & 8) == 0);
            int data = input.readerIndex();
            check(data <= end);
            entries[n] = new Entry(flags, children, redirect,
                ByteBufUtil.hexDump(input, data, end - data));
            input.readerIndex(end);
        }
        int root = input.j();
        check(!input.isReadable() && root >= 0 && root < count && entries[root].flags() == 0);
        int[] mapped = new int[count];
        java.util.Arrays.fill(mapped, -1);
        var order = new java.util.ArrayList<Integer>();
        var result = new java.util.ArrayList<Node>();
        number(order, mapped, root);
        for (int n = 0; n < order.size(); n++) {
            var entry = entries[order.get(n)];
            var children = new java.util.ArrayList<Integer>();
            for (int child : entry.children()) children.add(number(order, mapped, child));
            int redirect = entry.redirect() < 0 ? -1 : number(order, mapped, entry.redirect());
            result.add(new Node(entry.flags(), children, redirect, entry.data()));
        }
        check(result.size() == count);
        // The stock serializer interns identical terminal literals such
        // as "day" and "everything" across command branches. Renumber
        // only these leaves. All parent edges, including multiplicity
        // and order, and all argument data must still be identical.
        var literal = new java.util.HashMap<Node, Integer>();
        var distinct = new java.util.ArrayList<Node>();
        int[] ids = new int[count];
        for (int i = 0; i < count; i++) {
            var node = result.get(i);
            if (node.flags() == 5 && node.children().isEmpty() && node.redirect() < 0) {
                var prior = literal.putIfAbsent(node, distinct.size());
                if (prior != null) {
                    ids[i] = prior;
                    continue;
                }
            }
            ids[i] = distinct.size();
            distinct.add(node);
        }
        return distinct.stream().map(n -> new Node(n.flags(),
            n.children().stream().map(i -> ids[i]).toList(),
            n.redirect() < 0 ? -1 : ids[n.redirect()], n.data())).toList();
    }

    static void compare(py input, py encoded) throws Exception {
        var before = graph(input);
        var after = graph(encoded);
        if (before.size() != after.size())
            throw new AssertionError("changed command count " + before.size() + " -> " + after.size());
        for (int i = 0; i < before.size(); i++)
            if (!before.get(i).equals(after.get(i)))
                throw new AssertionError("changed command node " + i + ": " + before.get(i) + " -> " + after.get(i));
    }
}
