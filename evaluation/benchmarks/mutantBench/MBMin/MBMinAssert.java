class MBMin {

    // input[0] and input[1] are the two values (signed bytes, as required by the JML contract)
    public static void fuzzerTestOneInput(byte[] input) {
        if (input.length < 2) {
            return;
        }
        int r = MBMinImpl.min(input[0], input[1]);
        // runtime equivalent of the JML contract
        assert r == Math.min(input[0], input[1]);
    }
}
