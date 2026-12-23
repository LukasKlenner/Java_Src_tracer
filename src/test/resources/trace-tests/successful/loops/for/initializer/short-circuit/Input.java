class Input {
    public static void main(String[] args) {
        int x = 1;
        int sum = 0;
        for (boolean b = x > 0 && x < 3; b; b = false) {
            sum++;
        }
    }
}
