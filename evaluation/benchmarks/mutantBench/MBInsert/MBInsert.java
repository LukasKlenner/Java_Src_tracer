class MBInsert {

    // input[0] is the number to insert (a signed byte, as required by the JML contract)
    public static void fuzzerTestOneInput(byte[] input) {
        if (input.length < 1) {
            return;
        }
        MBInsertImpl.insert(input[0]);
    }
}
