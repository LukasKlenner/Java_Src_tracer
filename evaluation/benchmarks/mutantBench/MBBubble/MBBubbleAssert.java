class MBBubble {

    // input[0..4] are the five values (signed bytes, as required by the JML contract)
    public static void fuzzerTestOneInput(byte[] input) {
        if (input.length < 5) {
            return;
        }
        int[] r = MBBubbleImpl.sort(input[0], input[1], input[2], input[3], input[4]);
        // runtime equivalent of the JML contract: sorted in descending order and a permutation of the input
        int[] expected = {-input[0], -input[1], -input[2], -input[3], -input[4]};
        java.util.Arrays.sort(expected);
        assert r.length == 5;
        for (int i = 0; i < 5; i++) {
            assert r[i] == -expected[i];
        }
    }
}
