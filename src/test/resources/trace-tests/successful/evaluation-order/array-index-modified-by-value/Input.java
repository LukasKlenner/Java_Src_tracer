class Input {
    public static void main(String[] args) {
        int[] data = new int[] {5, 7, 9};
        int j = 2;
        data[j] = data[j-- - 1];
        if (data[2] == 7) {
            j = 0;
        }
    }
}
