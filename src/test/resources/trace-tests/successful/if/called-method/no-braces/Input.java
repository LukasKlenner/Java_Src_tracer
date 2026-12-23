class Input {
    static int compute(int x, int y) {
        if (y > 0)
            x = x / y;
        return x;
    }

    public static void main(String[] args) {
        int r = Input.compute(4, 2);
    }
}
