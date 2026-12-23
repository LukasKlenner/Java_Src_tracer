class Input {
    public static void main(String[] args) {
        int x = 3;
        x += x++ - 1;
        if (x == 5) {
            x = 0;
        }
    }
}
