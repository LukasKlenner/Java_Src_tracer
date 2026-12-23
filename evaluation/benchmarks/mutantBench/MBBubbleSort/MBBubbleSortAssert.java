class MBBubbleSort {

    // every byte of the input is one element of the array to sort
    public static void fuzzerTestOneInput(byte[] input) {
        int[] data = new int[input.length];
        for (int i = 0; i < input.length; i++) {
            data[i] = input[i];
        }
        int[] expected = data.clone();
        java.util.Arrays.sort(expected);
        new MBBubbleSortImpl().sort(data);
        // runtime equivalent of the JML contract: sorted and a permutation of the input
        assert java.util.Arrays.equals(data, expected);
    }
}
