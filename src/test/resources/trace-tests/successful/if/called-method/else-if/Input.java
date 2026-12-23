class Input {
    static int compute(int x, int y) {
        if (x == 0) {
            return 0;
        } else if (x / y == 1) {
            return 1;
        }
        return 2;
    }

    public static void main(String[] args) {
        int r = Input.compute(2, 2);
    }
}
