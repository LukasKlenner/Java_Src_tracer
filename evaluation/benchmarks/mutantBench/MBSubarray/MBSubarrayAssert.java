class MBSubarray {

    // input[0] and input[1] are the start and end index, the rest the array; shorter inputs pass a null array
    public static void fuzzerTestOneInput(byte[] input) {
        int[] array = null;
        int start = 0, end = 0;
        if (input.length >= 2) {
            start = input[0];
            end = input[1];
            array = new int[input.length - 2];
            for (int i = 0; i < array.length; i++) {
                array[i] = input[i + 2];
            }
        }
        int[] r = MBSubarrayImpl.subarray(array, start, end);
        // runtime equivalent of the JML contract
        if (array == null) {
            assert r == null;
        } else {
            int from = Math.max(start, 0);
            int length = Math.max(Math.min(end, array.length) - from, 0);
            assert r != null && r.length == length;
            for (int i = 0; i < length; i++) {
                assert r[i] == array[from + i];
            }
        }
    }
}
