class Input {
    static int count = 1;

    static int next() {
        count = 10;
        return 2;
    }

    public static void main(String[] args) {
        int sum = count + next();
        if (sum == 3) {
            count = 0;
        }
    }
}
