class MBMid {

    // input[0..2] are the three values (signed bytes, as required by the JML contract)
    public static void fuzzerTestOneInput(byte[] input) {
        if (input.length < 3) {
            return;
        }
        MBMidImpl.mid(input[0], input[1], input[2]);
    }
}
