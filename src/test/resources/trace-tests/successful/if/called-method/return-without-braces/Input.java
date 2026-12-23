class Input {
    static int compute(int x) {
        if (x < 0)
            return 0;
        else
            return x;
    }

    public static void main(String[] args) {
        int r = Input.compute(2);
    }
}
