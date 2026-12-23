class MBTriangle {

    // data[0..2] are the side lengths (signed bytes, as required by the JML contract)
    public static void fuzzerTestOneInput(byte[] data) {
        if (data.length < 3) {
            return;
        }
        int a = data[0], b = data[1], c = data[2];
        int r = MBTriangleImpl.classify(a, b, c);
        // runtime equivalent of the JML contract of MBTriangleImpl.classify
        if (a <= 0 || b <= 0 || c <= 0) {
            assert r == 4;
        } else if (a != b && a != c && b != c) {
            assert r == ((a + b < c || a + c < b || b + c < a) ? 4 : 1);
        } else if (a == b && b == c) {
            assert r == 3;
        } else if (a == b) {
            assert r == (a + b > c ? 2 : 4);
        } else if (a == c) {
            assert r == (a + c > b ? 2 : 4);
        } else {
            assert r == (b + c > a ? 2 : 4);
        }
    }
}
