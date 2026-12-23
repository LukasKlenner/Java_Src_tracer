class Input {
    public static void main(String[] args) {
        int[] arr = new int[]{1, 2};
        int sum = 0;
        int i = 0;
        while (i < arr.length) {
            i++;
            if (i == 1) {
                continue;
            }
            sum += i;
        }
    }
}
