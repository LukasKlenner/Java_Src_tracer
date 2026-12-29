class Input {
    static int firstEven(int[] arr) {
        int i = 0;
        while (1 < 2) {
            if (arr[i] % 2 == 0) {
                return i;
            }
            i++;
        }
    }

    public static void main(String[] args) {
        firstEven(new int[]{1, 3, 4});
    }
}
