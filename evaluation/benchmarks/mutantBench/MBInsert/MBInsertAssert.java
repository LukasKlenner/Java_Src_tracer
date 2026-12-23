class MBInsert {

    // input[0] is the number to insert (a signed byte, as required by the JML contract)
    public static void fuzzerTestOneInput(byte[] input) {
        if (input.length < 1) {
            return;
        }
        int[] r = MBInsertImpl.insert(input[0]);
        // runtime equivalent of the JML contract
        int[] expected = {-14, 6, 28, input[0]};
        java.util.Arrays.sort(expected);
        assert java.util.Arrays.equals(r, expected);
    }
}
