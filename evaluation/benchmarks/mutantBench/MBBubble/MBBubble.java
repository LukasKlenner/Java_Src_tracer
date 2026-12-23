class MBBubble {

    // input[0..4] are the five values (signed bytes, as required by the JML contract)
    public static void fuzzerTestOneInput(byte[] input) {
        if (input.length < 5) {
            return;
        }
        MBBubbleImpl.sort(input[0], input[1], input[2], input[3], input[4]);
    }
}
