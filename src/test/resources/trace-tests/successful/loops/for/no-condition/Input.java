class Input {
    static int firstEven(int[] arr) {
        for (int i = 0; ; i++) {
            if (arr[i] % 2 == 0) {
                return i;
            }
        }
    }

    public static void main(String[] args) {
        firstEven(new int[]{1, 3, 4});
    }
}
