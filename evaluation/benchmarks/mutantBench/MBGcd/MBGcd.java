class MBGcd {

    // input[0] and input[1] are u and v (signed bytes, as required by the JML contract)
    public static void fuzzerTestOneInput(byte[] input) {
        if (input.length < 2) {
            return;
        }
        MBGcdImpl.gcd(input[0], input[1]);
    }
}
