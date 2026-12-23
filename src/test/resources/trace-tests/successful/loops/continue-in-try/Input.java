class Input {
    public static void main(String[] args) {
        int sum = 0;
        for (int i = 0; i < 1; i++) {
            try {
                sum += i;
                continue;
            } finally {
                sum++;
            }
        }
    }
}
