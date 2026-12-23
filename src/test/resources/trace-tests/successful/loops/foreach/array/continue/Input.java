class Input {
    public static void main(String[] args) {
        int[] arr = new int[]{1, 2};
        int sum = 0;
        for (int x : arr) {
            if (x == 1) {
                continue;
            }
            sum += x;
        }
    }
}
