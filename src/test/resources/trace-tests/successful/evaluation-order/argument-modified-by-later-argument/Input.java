class Input {
    static int subtract(int a, int b) {
        return a - b;
    }

    public static void main(String[] args) {
        int x = 3;
        int difference = subtract(x, ++x);
        if (difference == -1) {
            x = 0;
        }
    }
}
