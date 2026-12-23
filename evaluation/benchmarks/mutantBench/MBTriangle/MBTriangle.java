class MBTriangle {

    // data[0..2] are the side lengths (signed bytes, as required by the JML contract)
    public static void fuzzerTestOneInput(byte[] data) {
        if (data.length < 3) {
            return;
        }
        MBTriangleImpl.classify(data[0], data[1], data[2]);
    }
}
