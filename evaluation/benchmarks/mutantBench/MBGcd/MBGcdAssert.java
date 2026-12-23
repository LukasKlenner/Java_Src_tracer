class MBGcd {

    // input[0] and input[1] are u and v (signed bytes, as required by the JML contract)
    public static void fuzzerTestOneInput(byte[] input) {
        if (input.length < 2) {
            return;
        }
        int u = input[0], v = input[1];
        int r = MBGcdImpl.gcd(u, v);
        // runtime equivalent of the JML contract
        int a = Math.abs(u), b = Math.abs(v);
        while (b != 0) {
            int t = a % b;
            a = b;
            b = t;
        }
        assert r == a;
    }
}
