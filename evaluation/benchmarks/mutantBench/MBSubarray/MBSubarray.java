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
        MBSubarrayImpl.subarray(array, start, end);
    }
}
