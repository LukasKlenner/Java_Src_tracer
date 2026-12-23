class Input {
    public static void main(String[] args) {
        int[] arr = new int[]{1, 2};
        int sum = 0;
        for (int i = 0; i < 2; i++) {
            for (int j = arr.length - 1; j > i; j--) {
                sum += j;
            }
        }
    }
}
