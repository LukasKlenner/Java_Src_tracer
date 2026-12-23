class MBBubbleSort {

    // every byte of the input is one element of the array to sort
    public static void fuzzerTestOneInput(byte[] input) {
        int[] data = new int[input.length];
        for (int i = 0; i < input.length; i++) {
            data[i] = input[i];
        }
        new MBBubbleSortImpl().sort(data);
    }
}
