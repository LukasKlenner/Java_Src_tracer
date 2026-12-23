class Input {
    public static void main(String[] args) {
        int i = 0;
        int sum = 0;
        do {
            i++;
            if (i == 1) {
                continue;
            }
            sum += i;
        } while (i < 2);
    }
}
