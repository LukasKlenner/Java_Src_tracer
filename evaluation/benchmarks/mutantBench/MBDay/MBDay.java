class MBDay {

    // input[0] is mapped to the day, input[1] to the month, input[2..3] to the year (ranges of the JML contract)
    public static void fuzzerTestOneInput(byte[] input) {
        if (input.length < 4) {
            return;
        }
        int day = (input[0] & 0xff) % 31 + 1;
        int month = (input[1] & 0xff) % 12 + 1;
        int year = ((input[2] & 0xff) << 8 | (input[3] & 0xff)) + 1;
        MBDayImpl.day(day, month, year);
    }
}
