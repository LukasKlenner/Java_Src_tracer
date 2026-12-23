class MBMid {

    // input[0..2] are the three values (signed bytes, as required by the JML contract)
    public static void fuzzerTestOneInput(byte[] input) {
        if (input.length < 3) {
            return;
        }
        int a = input[0], b = input[1], c = input[2];
        int r = MBMidImpl.mid(a, b, c);
        // runtime equivalent of the JML contract
        assert r == Math.max(Math.min(a, b), Math.min(Math.max(a, b), c));
    }
}
