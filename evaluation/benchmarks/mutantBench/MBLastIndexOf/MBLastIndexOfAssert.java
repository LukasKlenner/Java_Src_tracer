class MBLastIndexOf {

    // input[0] is the value to find, input[1] the start index, the rest the array; shorter inputs pass a null array
    public static void fuzzerTestOneInput(byte[] input) {
        int[] array = null;
        int valueToFind = 0, startIndex = 0;
        if (input.length >= 2) {
            valueToFind = input[0];
            startIndex = input[1];
            array = new int[input.length - 2];
            for (int i = 0; i < array.length; i++) {
                array[i] = input[i + 2];
            }
        }
        int r = MBLastIndexOfImpl.lastIndexOf(array, valueToFind, startIndex);
        // runtime equivalent of the JML contract
        int expected = -1;
        for (int i = 0; array != null && i < array.length && i <= startIndex; i++) {
            if (array[i] == valueToFind) {
                expected = i;
            }
        }
        assert r == expected;
    }
}
